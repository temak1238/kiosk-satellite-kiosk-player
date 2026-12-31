// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.content.Context;
import android.os.SystemClock;
import android.view.TextureView;
import android.view.View;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleExtractor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import me.jxl.kiosk.plugins.KsTheme;

/**
 * One title from start to stop, without any user interface. Picks between the original and a conversion, starts again
 * after failures and reports to Plex and Home Assistant. Main thread only.
 */
final class Playback implements Running {
    interface Listener {
        void changed();

        void cues(CueGroup cues);

        void lockNotice(String text, boolean alert);
    }

    private static final long TICK_MS = 1000;
    private static final long AWAKE_MS = 20_000;
    private static final long PING_MS = 30_000;
    private static final long COUNTDOWN_MS = 10_000;
    private static final long TIMELINE_MS = 10_000;
    private static final float DUCKED = 0.15f;
    /** Dropped pictures within ten seconds that show the device cannot keep up. */
    private static final int TOO_MANY_DROPPED = 80;
    /** Audio formats this device refused before, so the next title does not have to try again. */
    private static final Set<String> REFUSED_AUDIO = Collections.synchronizedSet(new HashSet<>());

    final Item item;
    /** Who started it. The video goes on for them when the kiosk user changes. */
    final Viewer viewer;
    final Plan plan = new Plan();
    /** Shown over the picture when set. */
    String problem = "";
    /** The next episode, once it is known. */
    Item next;
    /** The episode is over and the next one is offered. */
    boolean ended;
    /** Nobody touched the player for some episodes, so the next one waits for a tap. */
    boolean asking;
    boolean failed;
    float aspect;

    private final VideoPlugin plugin;
    /** From a view. The one from host.applicationContext() refuses the display questions the player asks. */
    final Context context;
    private final Recovery recovery = new Recovery();
    private Listener listener;
    private TextureView surface;
    private ExoPlayer player;
    private PlexServer server;
    private PlexServer.Converted converted;
    private String session = "";
    /** Rises with every load, so an answer to an older one is dropped. */
    private int loads;
    private boolean loading;
    private boolean released;
    private boolean wantPlay = true;
    private boolean everReady;
    private boolean tracksChosen;
    private boolean waitingForPlay;
    private long resumeAt;
    private final Set<Item.Marker> skipped = new HashSet<>();
    private boolean nextAsked;
    private long nextAt;
    private long lastAwake;
    private long lastPing;
    private long lastTimeline;
    private long droppedSince;
    private int dropped;
    private String published = "";

    Playback(VideoPlugin plugin, Context context, Item item, Viewer viewer) {
        this.plugin = plugin;
        this.context = context;
        this.viewer = viewer;
        this.item = item;
        Item.Stream audio = item.selected(Item.AUDIO);
        plan.badAudio = audio != null && REFUSED_AUDIO.contains(audio.codec);
    }

    @Override
    public Viewer viewer() {
        return viewer;
    }

    @Override
    public View createView(Context context, KsTheme theme) {
        return new PlayerView(context, plugin, theme, this);
    }

    @Override
    public void destroyView(View view) {
        ((PlayerView) view).detach();
    }

    // For the player view

    void attach(Listener l, TextureView view) {
        listener = l;
        surface = view;
        if (player != null) player.setVideoTextureView(view);
        changed();
    }

    void detach(TextureView view) {
        if (surface != view) return;
        if (player != null) player.clearVideoTextureView(view);
        surface = null;
        listener = null;
    }

    boolean playing() {
        return wantPlay && !failed;
    }

    /** True while there is no moving picture although there should be one. */
    boolean busy() {
        return !failed && !ended && (loading || player == null || wantPlay && player.getPlaybackState() != Player.STATE_READY);
    }

    long position() {
        return loading || player == null || player.getPlaybackState() == Player.STATE_IDLE ? resumeAt
            : Math.max(0, player.getCurrentPosition());
    }

    long duration() {
        long d = player == null || loading ? C.TIME_UNSET : player.getDuration();
        return d > 0 ? d : item.durationMs;
    }

    @Override
    public void toggle() {
        if (ended) {
            if (asking) plugin.playNext(this, true);
            else setPlaying(false);
            return;
        }
        if (failed) {
            failed = false;
            wantPlay = true;
            load(position());
            return;
        }
        setPlaying(!wantPlay);
    }

    @Override
    public void pause() {
        setPlaying(false);
    }

    private void setPlaying(boolean play) {
        if (wantPlay == play) return;
        wantPlay = play;
        if (ended) {
            // Between two episodes a pause only stops the countdown.
            asking = true;
            changed();
            return;
        }
        if (player != null) player.setPlayWhenReady(play);
        if (play && waitingForPlay) {
            waitingForPlay = false;
            load(resumeAt);
        } else {
            timeline(null);
        }
        changed();
    }

    void seek(long to) {
        long end = duration();
        long at = Math.max(0, end > 0 ? Math.min(to, Math.max(0, end - 1000)) : to);
        if (failed || ended) return;
        if (loading || player == null || player.getPlaybackState() == Player.STATE_IDLE) {
            // The stream that is on its way starts at the old place, so ask for a new one.
            if (!waitingForPlay) load(at);
            else resumeAt = at;
        } else {
            player.seekTo(at);
        }
        changed();
    }

    void setQuality(Plan.Quality q) {
        plan.quality = q;
        load(position());
    }

    /** Saves the choice in Plex and goes on with it at the same place. */
    void selectStream(int type, long id) {
        long at = position();
        item.select(type, id);
        if (type == Item.AUDIO) {
            Item.Stream s = item.selected(type);
            plan.badAudio = s != null && REFUSED_AUDIO.contains(s.codec);
        } else {
            plan.badSubtitle = false;
        }
        resumeAt = at;
        loading = true;
        loads++;
        if (player != null) player.stop();
        changed();
        plugin.fetch(viewer, s -> {
            s.selectStream(item, type, id);
            return true;
        }, (ok, error) -> {
            if (!released) load(at);
        });
    }

    // Loading

    void load(long fromMs) {
        if (released) return;
        resumeAt = fromMs;
        loading = true;
        failed = false;
        int id = ++loads;
        PlexServer.Converted old = converted;
        PlexServer oldServer = server;
        converted = null;
        if (player != null) player.stop();
        boolean direct = plan.direct();
        changed();
        plugin.background(() -> {
            if (old != null) oldServer.stopConversion(old.session);
            try {
                PlexServer s = plugin.server(viewer);
                PlexServer.Converted c = direct ? null : s.convert(item, plan, fromMs, plugin::log);
                // Not plugin.ui: a conversion must also be ended when the plugin stops meanwhile.
                plugin.main.post(() -> plugin.guard(() -> {
                    if (released || id != loads) {
                        if (c != null) plugin.background(() -> s.stopConversion(c.session));
                        return;
                    }
                    server = s;
                    converted = c;
                    session = c == null ? UUID.randomUUID().toString() : c.session;
                    open(fromMs);
                }));
            } catch (IOException | RuntimeException e) {
                int status = e instanceof PlexHttp.StatusException ? ((PlexHttp.StatusException) e).code : 0;
                plugin.ui(() -> {
                    if (id == loads) broke(String.valueOf(e.getMessage()), status, fromMs);
                });
            }
        });
    }

    private void open(long fromMs) {
        if (player == null) create();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(30_000)
            .setDefaultRequestProperties(converted == null ? server.sessionHeaders(session)
                : server.conversionHeaders(converted.variant, session));
        MediaSource source;
        if (converted != null) {
            source = new HlsMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(converted.url));
        } else {
            source = new ProgressiveMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(server.directUrl(item)));
            MediaSource extra = separateSubtitle(http);
            if (extra != null) source = new MergingMediaSource(source, extra);
        }
        tracksChosen = false;
        dropped = 0;
        problem = "";
        loading = false;
        lastPing = SystemClock.elapsedRealtime();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, converted != null || item.selected(Item.SUBTITLE) == null).build());
        player.setPlayWhenReady(wantPlay);
        player.setMediaSource(source, fromMs);
        player.prepare();
        plugin.log("Playing " + (converted == null ? "the original" : "a conversion (" + converted.variant + ")"));
        changed();
    }

    static String subtitleMime(String codec) {
        switch (codec) {
            case "srt": case "subrip": return MimeTypes.APPLICATION_SUBRIP;
            case "ass": case "ssa": return MimeTypes.TEXT_SSA;
            case "vtt": case "webvtt": return MimeTypes.TEXT_VTT;
            default: return null;
        }
    }

    private MediaSource separateSubtitle(DefaultHttpDataSource.Factory http) {
        Item.Stream s = item.selected(Item.SUBTITLE);
        String mime = s == null || s.key.isEmpty() ? null : subtitleMime(s.codec);
        if (mime == null) return null;
        Format format = new Format.Builder().setSampleMimeType(mime).setLanguage(s.language).build();
        return new ProgressiveMediaSource.Factory(http, () -> new Extractor[] {
            new SubtitleExtractor(new DefaultSubtitleParserFactory().create(format), format)
        }).createMediaSource(MediaItem.fromUri(server.subtitleUrl(s)));
    }

    private void create() {
        player = new ExoPlayer.Builder(context,
                new DefaultRenderersFactory(context).setEnableDecoderFallback(true),
                new ProgressiveMediaSource.Factory(new DefaultHttpDataSource.Factory()))
            // Wall panels often have little memory.
            .setLoadControl(new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 30_000, 1_500, 3_000)
                .setTargetBufferBytes(32 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false).build())
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            .build();
        // The assistant may still be talking when it was asked for this video.
        player.setVolume(plugin.assistantTalks() && plugin.flag("duck") ? DUCKED : 1f);
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                plugin.guard(() -> {
                    if (state == Player.STATE_READY) {
                        everReady = true;
                        findNext();
                    }
                    if (state == Player.STATE_ENDED && !released) {
                        plugin.ui(() -> {
                            if (plugin.isPlaying(Playback.this) && !ended) finished();
                        });
                    }
                    changed();
                });
            }

            @Override public void onVideoSizeChanged(VideoSize v) {
                if (v.width == 0 || v.height == 0) return;
                aspect = v.width * v.pixelWidthHeightRatio / v.height;
                plugin.guard(Playback.this::changed);
            }

            @Override public void onTracksChanged(Tracks tracks) {
                plugin.guard(() -> chooseTracks(tracks));
            }

            @Override public void onCues(CueGroup cues) {
                plugin.guard(() -> {
                    if (listener != null) listener.cues(cues);
                });
            }

            @Override public void onPlayerError(PlaybackException e) {
                plugin.guard(() -> playerError(e));
            }
        });
        player.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onDroppedVideoFrames(EventTime t, int count, long elapsed) {
                plugin.guard(() -> droppedFrames(count));
            }
        });
        if (surface != null) player.setVideoTextureView(surface);
        plugin.later(tick, TICK_MS);
    }

    // The next episode

    private void findNext() {
        if (nextAsked || !item.episode()) return;
        nextAsked = true;
        plugin.fetch(viewer, s -> s.following(item), (found, error) -> {
            if (released) return;
            next = found;
            changed();
        });
    }

    // Intro and credits

    enum Skip { NOTHING, INTRO, CREDITS, NEXT }

    /** What the button in the corner does right now. */
    Skip skip() {
        Item.Marker m = ended || failed || loading ? null : item.markerAt(position());
        if (m == null) return Skip.NOTHING;
        if (m.intro) return Skip.INTRO;
        if (!item.last(m, duration())) return Skip.CREDITS;
        return next == null ? Skip.NOTHING : Skip.NEXT;
    }

    void skipNow() {
        Item.Marker m = item.markerAt(position());
        if (m == null || ended) return;
        skipped.add(m);
        if (skip() == Skip.NEXT) plugin.playNext(this, true);
        else seek(m.endMs);
    }

    /** Skips by itself what the settings ask for, each part once. Going back on purpose shows it. */
    private void skipByItself() {
        Skip what = skip();
        boolean wanted = what == Skip.INTRO && plugin.on("skipIntro")
            || (what == Skip.CREDITS || what == Skip.NEXT) && plugin.on("skipCredits");
        Item.Marker m = wanted ? item.markerAt(position()) : null;
        if (m == null || !skipped.add(m)) return;
        if (what != Skip.NEXT) seek(m.endMs);
        else if (plugin.flag("autoplayNext")) finished();
    }

    /** Tells Plex that the episode was watched to the end, credits or not. */
    void done() {
        if (ended) return;
        timeline("stopped", duration());
        ended = true;
        if (player != null) player.setPlayWhenReady(false);
    }

    private void finished() {
        if (next == null || !plugin.flag("autoplayNext") || !plugin.allowed(viewer)) {
            plugin.stopPlayback();
            return;
        }
        done();
        asking = !plugin.mayGoOn();
        if (asking) wantPlay = false;
        nextAt = SystemClock.elapsedRealtime() + COUNTDOWN_MS;
        changed();
    }

    int secondsToNext() {
        return (int) Math.max(0, (nextAt - SystemClock.elapsedRealtime() + 999) / 1000);
    }

    // What the device can play

    /**
     * Makes the player use exactly the tracks chosen in Plex. Left alone it would quietly take another audio track,
     * perhaps in another language, when it cannot play the chosen one.
     */
    private void chooseTracks(Tracks tracks) {
        if (released || loading || tracksChosen || tracks.isEmpty()) return;
        tracksChosen = true;
        if (converted != null) return;
        List<Tracks.Group> audio = new ArrayList<>();
        List<Tracks.Group> text = new ArrayList<>();
        boolean picture = false;
        boolean pictureUsed = false;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() == C.TRACK_TYPE_AUDIO) audio.add(g);
            if (g.getType() == C.TRACK_TYPE_TEXT) text.add(g);
            if (g.getType() == C.TRACK_TYPE_VIDEO) {
                picture = true;
                pictureUsed |= g.isSelected();
            }
        }
        // Devices sometimes call a picture unsupported and play it anyway, so only a picture the player left out counts.
        if (picture && !pictureUsed) {
            convertInstead("the picture format", () -> plan.badVideo = true);
            return;
        }
        TrackSelectionParameters.Builder choice = player.getTrackSelectionParameters().buildUpon();
        Item.Stream wanted = item.selected(Item.AUDIO);
        if (wanted != null) {
            Tracks.Group g = pick(audio, item.ordinal(wanted), item.embedded(Item.AUDIO));
            if (g == null || !g.isTrackSupported(0, true)) {
                if (g != null) REFUSED_AUDIO.add(wanted.codec);
                convertInstead("audio " + wanted.codec, () -> plan.badAudio = true);
                return;
            }
            choice.setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), 0));
        }
        Item.Stream sub = item.selected(Item.SUBTITLE);
        if (sub != null) {
            int inside = item.embedded(Item.SUBTITLE);
            boolean separate = !sub.key.isEmpty();
            Tracks.Group g = separate
                ? (subtitleMime(sub.codec) == null || text.isEmpty() ? null : text.get(text.size() - 1))
                : pick(text, item.ordinal(sub), inside);
            if (g == null || !g.isTrackSupported(0, true)) {
                convertInstead("subtitle " + sub.codec, () -> plan.badSubtitle = true);
                return;
            }
            choice.setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), 0));
        }
        player.setTrackSelectionParameters(choice.build());
    }

    /** The track at a position, or null when the player sees another number of tracks than Plex does. */
    private static Tracks.Group pick(List<Tracks.Group> groups, int at, int expected) {
        return at >= 0 && groups.size() == expected && at < expected ? groups.get(at) : null;
    }

    private void convertInstead(String what, Runnable mark) {
        plugin.log("The device cannot play " + what + ", the server converts it");
        long at = position();
        mark.run();
        // Not from inside a callback of the player that is about to stop.
        loading = true;
        resumeAt = at;
        int id = ++loads;
        plugin.ui(() -> {
            if (!released && id == loads) load(at);
        });
    }

    private void droppedFrames(int count) {
        if (released || loading || plan.badVideo) return;
        long now = SystemClock.elapsedRealtime();
        if (now - droppedSince > 10_000) {
            droppedSince = now;
            dropped = 0;
        }
        dropped += count;
        if (dropped > TOO_MANY_DROPPED && player.isPlaying() && converted == null) {
            convertInstead("the picture fast enough", () -> plan.badVideo = true);
        }
    }

    // Failures

    private void playerError(PlaybackException e) {
        if (released || loading) return;
        Throwable cause = e.getCause();
        String text = e.getErrorCodeName() + (cause == null ? "" : ": " + cause.getMessage());
        int code = e.errorCode;
        int status = cause instanceof HttpDataSource.InvalidResponseCodeException
            ? ((HttpDataSource.InvalidResponseCodeException) cause).responseCode : 0;
        boolean audioOutput = code == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
            || code == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED;
        boolean format = code >= 3000 && code < 5000;
        if (audioOutput && !plan.badAudio) {
            convertInstead("this audio (" + text + ")", () -> plan.badAudio = true);
        } else if (format && !plan.badVideo) {
            convertInstead("this file (" + text + ")", () -> plan.badVideo = true);
        } else if (status > 0 || code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                || code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                || code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED) {
            broke(text, status, player.getCurrentPosition());
        } else {
            fail(text);
        }
    }

    /** The connection or the server failed. Starts again at the same place, or gives up after a few attempts. */
    private void broke(String message, int status, long at) {
        if (released) return;
        resumeAt = at;
        long wait = Recovery.worthRetrying(status, !plan.direct() && everReady) ? recovery.next() : -1;
        if (wait < 0) {
            fail(message);
            return;
        }
        if (!wantPlay) {
            waitingForPlay = true;
            loading = false;
            plugin.log("Connection lost while paused: " + message);
            return;
        }
        plugin.log("Reconnecting in " + wait + " ms: " + message);
        problem = T.s("Verbindung unterbrochen, verbinde neu …", "Connection lost, reconnecting …");
        loading = true;
        int id = ++loads;
        changed();
        plugin.later(() -> {
            if (!released && id == loads) load(at);
        }, wait);
    }

    private void fail(String message) {
        if (released) return;
        plugin.log("Playback failed: " + message);
        resumeAt = position();
        loading = false;
        failed = true;
        problem = T.s("Das Video lässt sich gerade nicht abspielen.", "The video cannot be played right now.")
            + "\n" + message;
        changed();
    }

    // Around the playback

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (released) return;
            long now = SystemClock.elapsedRealtime();
            if (ended) {
                if (!asking && now >= nextAt) {
                    plugin.playNext(Playback.this, false);
                    return;
                }
                changed();
                plugin.later(this, TICK_MS);
                return;
            }
            boolean moving = player.isPlaying();
            recovery.tick(moving, now);
            if (moving && now - lastAwake >= AWAKE_MS) {
                lastAwake = now;
                plugin.host.executeCommand("postponeScreensaver", Collections.emptyMap(), (ok, data, error) -> { });
            }
            if (moving) skipByItself();
            if (ended) {
                plugin.later(this, TICK_MS);
                return;
            }
            if (now - lastTimeline >= TIMELINE_MS) timeline(null);
            if (converted != null && now - lastPing >= PING_MS) {
                lastPing = now;
                PlexServer s = server;
                String id = converted.session;
                plugin.background(() -> {
                    try {
                        s.ping(id);
                    } catch (IOException e) {
                        plugin.log("Ping failed: " + e.getMessage());
                    }
                });
            }
            changed();
            plugin.later(this, TICK_MS);
        }
    };

    private void timeline(String forced) {
        timeline(forced, -1);
    }

    private void timeline(String forced, long place) {
        if (player == null || server == null || !everReady || ended) return;
        lastTimeline = SystemClock.elapsedRealtime();
        String state = forced != null ? forced : !wantPlay ? "paused" : busy() ? "buffering" : "playing";
        long at = place >= 0 ? place : player.getPlaybackState() == Player.STATE_ENDED ? duration() : position();
        long length = duration();
        PlexServer s = server;
        String id = session;
        plugin.inOrder(() -> {
            try {
                String end = s.timeline(item, id, state, at, length);
                if (end != null) plugin.log("Plex wants to end the playback: " + end);
            } catch (IOException e) {
                plugin.log("Progress report failed: " + e.getMessage());
            }
        });
    }

    @Override
    public void kioskEvent(String event, Map<String, Object> payload) {
        if (released || payload == null) return;
        if ("ks.voice.state".equals(event)) {
            boolean talking = VideoPlugin.talking(payload);
            if (player != null) player.setVolume(talking && plugin.flag("duck") ? DUCKED : 1f);
        } else if ("ks.screensaver.state".equals(event) && Boolean.TRUE.equals(payload.get("active"))
                || "ks.screen.state".equals(event) && Boolean.FALSE.equals(payload.get("on"))) {
            // Nobody sees the picture any more.
            setPlaying(false);
        }
    }

    private void changed() {
        if (released) return;
        String state = failed ? "error" : !wantPlay ? "paused" : busy() ? "loading" : "playing";
        if (!state.equals(published)) {
            published = state;
            plugin.publishState(state, item.fullTitle());
        }
        if (listener != null) listener.changed();
    }

    @Override
    public void lockNotice(String text, boolean alert) {
        if (listener != null) listener.lockNotice(text, alert);
    }

    @Override
    public void release() {
        if (released) return;
        if (everReady) {
            timeline("stopped");
            item.resumeMs = ended || player.getPlaybackState() == Player.STATE_ENDED ? 0 : position();
        }
        released = true;
        loads++;
        if (player != null) player.release();
        player = null;
        if (converted != null) {
            PlexServer s = server;
            String id = converted.session;
            plugin.background(() -> s.stopConversion(id));
        }
        listener = null;
    }
}
