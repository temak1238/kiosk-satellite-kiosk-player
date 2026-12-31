// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.KsViewContext;

/** Plays one title and measures how it goes. Everything here runs on the main thread. */
final class PlayerPane extends FrameLayout {
    private static final long TICK_MS = 1000;
    private static final long AWAKE_MS = 20_000;
    private static final long PING_MS = 30_000;
    private static final long TIMELINE_MS = 10_000;
    private static final float DUCKED = 0.15f;

    private final VideoTestPlugin plugin;
    private final PlexServer.Item item;
    private final PlexServer.Quality quality;
    private final TextureView surface;
    private final LinearLayout controls;
    private final TextView playPause;
    private final TextView clock;
    private final TextView info;
    private final SeekBar seek;

    private ExoPlayer player;
    private PlexServer server;
    private PlexServer.Stream stream;
    private final Recovery recovery = new Recovery();
    /** One playback as Plex sees it. The file requests and the progress reports carry the same one. */
    private String session = "";
    private boolean played;
    private boolean everReady;
    /** Broke while paused. Starts again once the user presses play. */
    private boolean waitingForPlay;
    private long resumeAt;
    private long lastTimeline;
    private volatile boolean timelineFailed;
    private boolean released;
    private boolean dragging;
    private long startedAt;
    private long firstFrameMs = -1;
    private long lastAwake;
    private long lastPing;
    private int dropped;
    private int stalls;
    private int screensavers;
    private int wakeWords;
    private String video = "-";
    private String audio = "-";
    private String videoDecoder = "-";
    private String audioDecoder = "-";
    private String size = "-";
    private String problem = "";

    PlayerPane(Context context, VideoTestPlugin plugin, KsTheme theme, KsViewContext shell, PlexServer.Item item,
            PlexServer.Quality quality) {
        super(context);
        this.plugin = plugin;
        this.item = item;
        this.quality = quality;
        setBackgroundColor(Color.BLACK);
        setKeepScreenOn(true);

        surface = new TextureView(context);
        addView(surface, new LayoutParams(-1, -1, Gravity.CENTER));

        info = new TextView(context);
        info.setTextColor(Color.WHITE);
        info.setTextSize(13);
        info.setBackgroundColor(0x99000000);
        info.setPadding(theme.px(12), theme.px(8), theme.px(12), theme.px(8));
        LayoutParams infoLp = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        infoLp.setMargins(theme.px(16), theme.px(shell.headerInsetDp() + 8), theme.px(16), 0);
        addView(info, infoLp);

        controls = new LinearLayout(context);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setBackgroundColor(0xB3000000);
        controls.setPadding(theme.px(16), theme.px(10), theme.px(16), theme.px(10));
        playPause = button(theme, "Pause", () -> {
            if (player != null) player.setPlayWhenReady(!player.getPlayWhenReady());
        });
        button(theme, "−30 s", () -> skip(-30_000));
        button(theme, "+30 s", () -> skip(30_000));
        seek = new SeekBar(context);
        theme.styleSlider(seek);
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {}
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                if (player != null && player.getDuration() > 0) {
                    player.seekTo(player.getDuration() * bar.getProgress() / 1000);
                }
            }
        });
        controls.addView(seek, new LinearLayout.LayoutParams(0, -2, 1));
        clock = new TextView(context);
        clock.setTextColor(Color.WHITE);
        clock.setTextSize(14);
        controls.addView(clock, new LinearLayout.LayoutParams(-2, -2));
        addView(controls, new LayoutParams(-1, -2, Gravity.BOTTOM));

        setOnClickListener(v -> {
            int next = controls.getVisibility() == VISIBLE ? GONE : VISIBLE;
            controls.setVisibility(next);
            info.setVisibility(next);
        });
        showInfo();
    }

    private TextView button(KsTheme theme, String text, Runnable action) {
        TextView v = new TextView(getContext());
        v.setText(text);
        v.setGravity(Gravity.CENTER);
        theme.stylePill(v, false);
        v.setTextColor(Color.WHITE);
        v.setMinHeight(theme.px(44));
        v.setOnClickListener(x -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = theme.px(8);
        controls.addView(v, lp);
        return v;
    }

    private String mode() {
        return quality == null ? "DIRECT" : "CONVERTED " + quality.label;
    }

    void start() {
        startedAt = SystemClock.elapsedRealtime();
        plugin.report.add("---- " + mode() + " | source: " + item.tech());
        load(item.resumeMs);
    }

    /** Gets a stream and plays it from the given place. Also used to start again after a failure. */
    private void load(long fromMs) {
        resumeAt = fromMs;
        PlexServer.Stream old = stream;
        PlexServer oldServer = server;
        stream = null;
        plugin.background(() -> {
            if (old != null) oldServer.stopConversion(old.session);
            try {
                PlexServer s = plugin.server();
                PlexServer.Stream st = quality == null ? null
                    : s.startConversion(item, quality, fromMs, plugin.report::add);
                // Not View.post: a view that already left the screen would never run it.
                plugin.main.post(() -> {
                    if (released) {
                        if (st != null) plugin.background(() -> s.stopConversion(st.session));
                        return;
                    }
                    server = s;
                    stream = st;
                    session = st == null ? UUID.randomUUID().toString() : st.session;
                    open(fromMs);
                });
            } catch (IOException | RuntimeException e) {
                int status = e instanceof PlexHttp.StatusException ? ((PlexHttp.StatusException) e).code : 0;
                plugin.main.post(() -> broke(String.valueOf(e.getMessage()), status, fromMs));
            }
        });
    }

    private void open(long fromMs) {
        if (player == null) create();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(30_000)
            .setDefaultRequestProperties(stream == null ? server.sessionHeaders(session)
                : server.conversionHeaders(stream.variant, stream.session));
        MediaSource source = stream == null
            ? new ProgressiveMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(server.directUrl(item)))
            : new HlsMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(stream.url));
        played = false;
        player.setMediaSource(source, fromMs);
        player.prepare();
        lastPing = SystemClock.elapsedRealtime();
        problem = "";
        showInfo();
    }

    @SuppressLint("UnsafeOptInUsageError")
    private void create() {
        ProgressiveMediaSource.Factory files = new ProgressiveMediaSource.Factory(new DefaultHttpDataSource.Factory());
        player = new ExoPlayer.Builder(getContext(),
                new DefaultRenderersFactory(getContext()).setEnableDecoderFallback(true), files)
            // Wall panels often have little memory.
            .setLoadControl(new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 30_000, 1_500, 3_000)
                .setTargetBufferBytes(32 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false).build())
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            .build();
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    played = true;
                    everReady = true;
                }
                // Seeking also buffers, but that is reported through the discontinuity below.
                if (state == Player.STATE_BUFFERING && played) stalls++;
                if (state == Player.STATE_ENDED) plugin.report.add("Reached the end");
                showInfo();
            }

            @Override public void onPositionDiscontinuity(Player.PositionInfo a, Player.PositionInfo b, int reason) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && played) {
                    played = false;
                    plugin.report.add("Seek to " + time(b.positionMs));
                }
            }

            @Override public void onPlayWhenReadyChanged(boolean play, int reason) {
                playPause.setText(play ? "Pause" : "Play");
                if (play && waitingForPlay) {
                    waitingForPlay = false;
                    load(resumeAt);
                } else {
                    timeline(null);
                }
            }

            @Override public void onVideoSizeChanged(VideoSize v) {
                if (v.width == 0 || v.height == 0) return;
                size = v.width + "x" + v.height;
                fit(v.width * v.pixelWidthHeightRatio / v.height);
            }

            @Override public void onRenderedFirstFrame() {
                if (firstFrameMs < 0) {
                    firstFrameMs = SystemClock.elapsedRealtime() - startedAt;
                    plugin.report.add("First picture after " + firstFrameMs + " ms");
                }
                showInfo();
            }

            @Override public void onTracksChanged(Tracks tracks) {
                for (int type : new int[] {C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO}) {
                    if (tracks.containsType(type) && !tracks.isTypeSupported(type)) {
                        problem = type == C.TRACK_TYPE_AUDIO
                            ? T.s("Das Gerät kann die Tonspur nicht abspielen", "The device cannot play the audio track")
                            : T.s("Das Gerät kann das Bild nicht abspielen", "The device cannot play the video track");
                        plugin.report.add("UNSUPPORTED " + (type == C.TRACK_TYPE_AUDIO ? "audio " : "video ")
                            + formats(tracks, type));
                    }
                }
                showInfo();
            }

            @Override public void onPlayerError(PlaybackException e) {
                Throwable cause = e.getCause();
                String text = e.getErrorCodeName() + (cause == null ? "" : ": " + cause.getMessage());
                int status = status(cause);
                boolean network = e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                    || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                    || e.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED;
                if (status > 0 || network) broke(text, status, player.getCurrentPosition());
                else fail(text);
            }
        });
        player.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(EventTime t, String name, long at, long took) {
                videoDecoder = name;
            }

            @Override public void onAudioDecoderInitialized(EventTime t, String name, long at, long took) {
                audioDecoder = name;
            }

            @Override public void onVideoInputFormatChanged(EventTime t, Format f, DecoderReuseEvaluation r) {
                video = f.sampleMimeType;
            }

            @Override public void onAudioInputFormatChanged(EventTime t, Format f, DecoderReuseEvaluation r) {
                audio = f.sampleMimeType + " " + f.channelCount + "ch";
            }

            @Override public void onLoadError(EventTime t, LoadEventInfo load, MediaLoadData data, IOException e,
                    boolean wasCanceled) {
                // The first sign of trouble, often long before the picture stops.
                plugin.report.add("Loading failed at " + position() + ": " + e.getMessage() + reason(e));
            }

            @Override public void onDroppedVideoFrames(EventTime t, int count, long elapsed) {
                dropped += count;
            }
        });
        player.setVideoTextureView(surface);
        player.setPlayWhenReady(true);
        postDelayed(tick, TICK_MS);
    }

    private static int status(Throwable cause) {
        return cause instanceof HttpDataSource.InvalidResponseCodeException
            ? ((HttpDataSource.InvalidResponseCodeException) cause).responseCode : 0;
    }

    /** What the server wrote with a refusal, shortened to one line. */
    private static String reason(Throwable e) {
        if (!(e instanceof HttpDataSource.InvalidResponseCodeException)) return "";
        byte[] body = ((HttpDataSource.InvalidResponseCodeException) e).responseBody;
        String text = body == null ? "" : new String(body, 0, Math.min(body.length, 600), java.nio.charset.StandardCharsets.UTF_8)
            .replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
        return text.isEmpty() ? "" : " (" + text.substring(0, Math.min(text.length(), 160)) + ")";
    }

    /** The connection or the server failed. Starts again at the same place, or gives up after a few attempts. */
    private void broke(String message, int status, long at) {
        if (released) return;
        resumeAt = at;
        long wait = Recovery.worthRetrying(status, quality != null && everReady) ? recovery.next() : -1;
        if (wait < 0) {
            fail(message);
            return;
        }
        if (player != null && !player.getPlayWhenReady()) {
            waitingForPlay = true;
            plugin.report.add("Broke while paused at " + time(at) + ", starts again with Play: " + message);
            return;
        }
        problem = T.s("Verbindung unterbrochen, verbinde neu …", "Connection lost, reconnecting …");
        plugin.report.add("RECONNECT " + recovery.total() + " at " + time(at) + " in " + wait + " ms: " + message);
        showInfo();
        plugin.main.postDelayed(() -> {
            if (!released) load(at);
        }, wait);
    }

    /** Reports to Plex what happens right now, or the given state. */
    private void timeline(String forced) {
        if (player == null || server == null || !everReady || !plugin.flag("reportProgress")) return;
        lastTimeline = SystemClock.elapsedRealtime();
        String state = forced != null ? forced : !player.getPlayWhenReady() ? "paused"
            : player.getPlaybackState() == Player.STATE_READY ? "playing" : "buffering";
        long at = player.getCurrentPosition();
        long duration = player.getDuration();
        PlexServer s = server;
        String id = session;
        plugin.inOrder(() -> {
            try {
                String end = s.timeline(item, id, state, at, duration);
                if (end != null) plugin.report.add("Plex wants to end the playback: " + end);
                if (timelineFailed) plugin.report.add("Progress reports work again");
                timelineFailed = false;
            } catch (IOException e) {
                if (!timelineFailed) plugin.report.add("Progress report failed: " + e.getMessage());
                timelineFailed = true;
            }
        });
    }

    private static String formats(Tracks tracks, int type) {
        StringBuilder sb = new StringBuilder();
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() == type && g.length > 0) sb.append(g.getTrackFormat(0).sampleMimeType).append(' ');
        }
        return sb.toString().trim();
    }

    /** Runs once a second while the player exists. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (released || player == null) return;
            long now = SystemClock.elapsedRealtime();
            if (player.isPlaying() && plugin.flag("keepAwake") && now - lastAwake >= AWAKE_MS) {
                lastAwake = now;
                plugin.command("postponeScreensaver");
            }
            recovery.tick(player.isPlaying(), now);
            if (now - lastTimeline >= TIMELINE_MS) timeline(null);
            if (stream != null && now - lastPing >= PING_MS) {
                lastPing = now;
                PlexServer s = server;
                String id = stream.session;
                plugin.background(() -> {
                    try {
                        s.ping(id);
                    } catch (IOException e) {
                        plugin.report.add("Ping failed: " + e.getMessage());
                    }
                });
            }
            showInfo();
            postDelayed(this, TICK_MS);
        }
    };

    private void skip(long by) {
        if (player == null) return;
        long to = Math.max(0, player.getCurrentPosition() + by);
        if (player.getDuration() > 0) to = Math.min(to, player.getDuration());
        player.seekTo(to);
    }

    void kioskEvent(String event, Map<String, Object> payload) {
        if (released || payload == null) return;
        if ("ks.screensaver.state".equals(event)) {
            boolean active = Boolean.TRUE.equals(payload.get("active"));
            if (active) screensavers++;
            plugin.report.add("Screensaver " + (active ? "STARTED" : "ended") + " at " + position());
        } else if ("ks.wakeword.detected".equals(event)) {
            wakeWords++;
            plugin.report.add("Wake word heard at " + position());
        } else if ("ks.voice.state".equals(event)) {
            Object state = payload.get("state");
            boolean busy = state != null && !"idle".equals(state);
            if (player != null) player.setVolume(busy && plugin.flag("duck") ? DUCKED : 1f);
            plugin.report.add("Assistant " + state + " at " + position());
        }
    }

    private void fail(String message) {
        if (released) return;
        problem = message;
        plugin.report.add("ERROR " + message);
        controls.setVisibility(VISIBLE);
        info.setVisibility(VISIBLE);
        showInfo();
    }

    private String position() {
        return player == null ? "-" : time(player.getCurrentPosition());
    }

    private void showInfo() {
        StringBuilder sb = new StringBuilder(mode());
        if (firstFrameMs < 0 && problem.isEmpty()) {
            sb.append('\n').append(quality == null ? T.s("Lädt …", "Loading …")
                : T.s("Server bereitet den Film vor …", "The server prepares the video …"));
        }
        if (!problem.isEmpty()) sb.append("\n⚠ ").append(problem);
        sb.append("\n").append(measurements());
        info.setText(sb);
        if (player == null) return;
        long duration = Math.max(0, player.getDuration());
        clock.setText(position() + " / " + time(duration));
        if (!dragging && duration > 0) seek.setProgress((int) (player.getCurrentPosition() * 1000 / duration));
    }

    private String measurements() {
        return "video " + video + " " + size + " [" + videoDecoder + "]\naudio " + audio + " [" + audioDecoder + "]\n"
            + "dropped " + dropped + ", stalls " + stalls + ", reconnects " + recovery.total() + ", screensaver " + screensavers + ", wake word " + wakeWords;
    }

    /** Sizes the picture to the largest area with the right shape. */
    private void fit(float aspect) {
        post(() -> {
            int w = getWidth();
            int h = getHeight();
            if (released || w == 0 || h == 0) return;
            LayoutParams lp = (LayoutParams) surface.getLayoutParams();
            boolean wide = aspect > (float) w / h;
            lp.width = wide ? w : Math.round(h * aspect);
            lp.height = wide ? Math.round(w / aspect) : h;
            surface.setLayoutParams(lp);
            currentAspect = aspect;
        });
    }

    private float currentAspect;

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (currentAspect > 0) fit(currentAspect);
    }

    void release() {
        if (released) return;
        String at = position();
        timeline("stopped");
        // The list still holds the old place. A second start in another mode continues here.
        if (player != null && everReady) {
            item.resumeMs = player.getPlaybackState() == Player.STATE_ENDED ? 0 : player.getCurrentPosition();
        }
        released = true;
        removeCallbacks(tick);
        plugin.report.add("Stopped at " + at + " | first picture " + firstFrameMs + " ms | "
            + measurements().replace('\n', ' '));
        if (player != null) player.release();
        player = null;
        if (stream != null) {
            PlexServer s = server;
            String id = stream.session;
            plugin.background(() -> s.stopConversion(id));
        }
    }

    private static String time(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
            : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
