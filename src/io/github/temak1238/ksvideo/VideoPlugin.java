// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.OverlayFactory;
import me.jxl.kiosk.plugins.OverlaySpec;
import me.jxl.kiosk.plugins.PluginHost;

/** Entry point: settings, background work, the parental lock, Home Assistant entities and the running playback. */
public final class VideoPlugin implements KioskPlugin {
    private static final String SWITCH = "video_allowed";
    private static final String LOCK_IN = "video_lock_in";
    private static final String OVERLAY = "player";

    final Handler main = new Handler(Looper.getMainLooper());
    PluginHost host;
    Images images;
    private ExecutorService io;
    /** Progress reports go one by one, so "stopped" cannot overtake "playing". */
    private ExecutorService reports;
    private volatile Map<String, Object> settings = Collections.emptyMap();
    private volatile boolean verified;
    private volatile boolean stopped;
    /** The person active on the kiosk, as {@link Viewer#of} takes it. */
    private volatile String person;
    /** Name of the active kiosk user. */
    volatile String userName = "";
    volatile Viewer viewer = Viewer.of(null, "", null);
    /** Whether this screen only shows the voice turns of another kiosk. */
    private volatile boolean companion;
    private volatile boolean voiceOn;
    private volatile String heard = "";
    /** The press of the sign-in button that is still going, or null. */
    private volatile String signInRun;

    // Main thread only.
    private final Music music = new Music(new Music.Control() {
        @Override public void music(String command) {
            host.executeCommand("sendspinControl", Collections.singletonMap("command", command), (ok, data, error) -> {
                if (!ok) log("Music " + command + ": " + error);
            });
        }

        @Override public void pauseVideo() {
            if (playback != null) playback.pause();
        }
    });
    private final Countdown countdown = new Countdown();
    private int publishedMinutes = -1;
    private int ticks;
    /** What was asked for by voice and still waits for the library to open. */
    private Voice.Request request;
    private long requestedAt;
    private int voiceRound;
    /** The last voice state, for a video that starts while the assistant still talks. */
    private Map<String, Object> voiceState = Collections.emptyMap();
    BrowseView view;
    private Running playback;
    private YouTube youtube;
    private Google google;

    @Override
    public void start(PluginHost host, Map<String, Object> settings) {
        this.host = host;
        this.settings = new HashMap<>(settings);
        io = Executors.newCachedThreadPool();
        reports = Executors.newSingleThreadExecutor();
        images = new Images(this);
        File accounts = null;
        try {
            accounts = new File(host.dataDirectory(), "google.json");
        } catch (RuntimeException | LinkageError e) {
            log("No plugin storage, Google sign-ins last until the next start");
        }
        google = new Google("https://oauth2.googleapis.com", "https://www.googleapis.com", accounts);
        google.client(text("googleClientId"), text("googleClientSecret"));
        youtube = new YouTube(google);
        if (text("clientId").isEmpty()) save(Collections.singletonMap("clientId", UUID.randomUUID().toString()));
        for (String e : new String[] {"screensaver.state", "screen.state", "voice.state", "user.state", "player.state"}) host.subscribe(e);
        host.executeCommand("getNowPlaying", Collections.emptyMap(), (ok, data, error) -> {
            if (ok && data instanceof Map) musicState((Map<?, ?>) data);
        });
        viewer = Viewer.of(settings.get("people"), text("guestUser"), null);
        host.executeCommand("getActiveUser", Collections.emptyMap(), (ok, data, error) -> {
            // An event that came first is newer.
            if (person == null) activeUser(ok && data instanceof Map ? (Map<?, ?>) data : Collections.emptyMap());
        });
        host.registerView("library", new BrowseView.Factory(this));
        listenToVoice();
        publishAllowed();
        publishState("ready", "");
        ui(this::resumeCountdown);
    }

    @Override
    public void configure(Map<String, Object> settings) {
        String account = text("serverUrl") + text("token") + text("accountToken");
        Object channels = youtubeSettings(this.settings);
        Map<String, Object> next = new HashMap<>(settings);
        // The settings page never shows the lock. Only Home Assistant changes it, whatever else arrives here.
        boolean allowed = allowed();
        boolean tampered = allowed == Boolean.FALSE.equals(next.put("videoAllowed", allowed));
        // The same goes for a countdown to the lock.
        String lockAt = text("lockAt");
        Object givenLockAt = next.put("lockAt", lockAt);
        this.settings = next;
        if (tampered) host.updateSettings(Collections.singletonMap("videoAllowed", allowed));
        if (!lockAt.equals(givenLockAt == null ? "" : givenLockAt.toString())) {
            host.updateSettings(Collections.singletonMap("lockAt", lockAt));
        }
        listenToVoice();
        verified = false;
        boolean accountChanged = !account.equals(text("serverUrl") + text("token") + text("accountToken"))
            || !channels.equals(youtubeSettings(next));
        google.client(text("googleClientId"), text("googleClientSecret"));
        ui(() -> updateViewer(accountChanged));
    }

    @Override
    public void execute(String command, Map<String, Object> arguments) {
        ui(() -> {
            if (playback == null) return;
            if ("playPause".equals(command)) playback.toggle();
            else if ("stop".equals(command)) stopPlayback();
        });
    }

    @Override
    public void onEvent(String event, Map<String, Object> payload) {
        if (("switch." + SWITCH).equals(event)) {
            allow(Boolean.TRUE.equals(payload.get("on")));
            return;
        }
        if (("number." + LOCK_IN).equals(event)) {
            Object value = payload.get("value");
            ui(() -> lockIn(value instanceof Number ? ((Number) value).doubleValue() : 0));
            return;
        }
        if ("ks.user.state".equals(event)) {
            activeUser(payload);
            return;
        }
        if ("ks.player.state".equals(event)) {
            musicState(payload);
            return;
        }
        if ("ks.voice.text".equals(event)) {
            voiceText(payload);
            return;
        }
        if ("ks.voice.state".equals(event)) {
            companion = Boolean.TRUE.equals(payload.get("companion"));
            ui(() -> voiceState = payload);
        }
        if (event.startsWith("settings.")) {
            settingsEvent(event, payload);
            return;
        }
        ui(() -> {
            if (playback == null) return;
            if ("overlay.closed".equals(event)) {
                if (OVERLAY.equals(payload.get("key"))) stopPlayback();
            } else {
                playback.kioskEvent(event, payload);
            }
        });
    }

    @Override
    public void stop() {
        main.post(() -> {
            guard(() -> {
                if (playback != null) playback.release();
                playback = null;
                if (view != null) view.dispose();
            });
            stopped = true;
            images.close();
            youtube.close();
            // After the release, so the last progress report and the end of a conversion still go out.
            io.shutdown();
            reports.shutdown();
        });
    }

    // Voice

    private synchronized void listenToVoice() {
        boolean want = flag("voice");
        if (want == voiceOn) return;
        try {
            if (want) host.subscribe("voice.text");
            else host.unsubscribe("voice.text");
        } catch (RuntimeException | LinkageError e) {
            log("Voice: " + e.getMessage());
        }
        voiceOn = want;
        heard = "";
    }

    /** Everything said to the assistant arrives here. What is not for this player is dropped at once and never logged. */
    private void voiceText(Map<String, Object> payload) {
        Object said = Boolean.TRUE.equals(payload.get("announcement")) ? null : payload.get("command");
        String command = said == null ? "" : said.toString().trim();
        if (command.equals(heard)) return;
        heard = command;
        if (command.isEmpty()) return;
        Voice.Request r = companion ? null : Voice.parse(command);
        ui(() -> {
            int id = ++voiceRound;
            if (r == null) return;
            // Some assistants send the words while they are still being spoken.
            later(() -> {
                if (id == voiceRound && voiceOn) request(r);
            }, 500);
        });
    }

    private void request(Voice.Request r) {
        // Whoever is locked out does not end the video of somebody else.
        if (playback != null && !allowed(viewer)) return;
        request = r;
        requestedAt = SystemClock.elapsedRealtime();
        host.executeCommand("stopScreensaver", Collections.emptyMap(), (ok, data, error) -> { });
        if (playback != null && view != null) {
            view.restart();
            return;
        }
        // Kiosk Satellite refuses this for people who may not use the view.
        host.executeCommand("openPluginView", Collections.singletonMap("id", "kiosk-player/library"), (ok, data, error) -> ui(() -> {
            if (!ok) {
                request = null;
                log("Voice: " + error);
            } else if (request != null && view != null) {
                view.restart();
            }
        }));
    }

    static boolean talking(Map<String, Object> voiceState) {
        Object state = voiceState.get("state");
        return state != null && !"idle".equals(state);
    }

    boolean assistantTalks() {
        return talking(voiceState);
    }

    /** Leaves time to enter a PIN. */
    boolean requested() {
        if (request != null && SystemClock.elapsedRealtime() - requestedAt > 120_000) request = null;
        return request != null;
    }

    Voice.Request takeRequest() {
        Voice.Request r = request;
        request = null;
        return r;
    }

    // Who watches

    private void activeUser(Map<?, ?> user) {
        Object entity = Boolean.TRUE.equals(user.get("isGuest")) ? Viewer.GUEST : user.get("personEntity");
        Object name = user.get("name");
        userName = name == null ? "" : name.toString().trim();
        person = entity == null ? "" : entity.toString().trim();
        ui(() -> {
            Viewer before = viewer;
            updateViewer(false);
            // Two people can share a Plex user. Only the name in the header changes then.
            if (viewer == before && view != null) view.nameChanged();
        });
    }

    private void updateViewer(boolean always) {
        Viewer next = Viewer.of(settings.get("people"), text("guestUser"), person);
        if (!always && next.same(viewer)) return;
        viewer = next;
        images.clear();
        if (playback == null) publishState("ready", "");
        if (view != null) view.userChanged();
    }

    /** Gets the access of the active Plex user. The error is a {@link PlexAccount.PinException} when a PIN is needed. */
    void unlockUser(String pin, Done<Boolean> done, Runnable askPin) {
        Viewer v = viewer;
        background(() -> {
            String error = null;
            boolean ask = false;
            try {
                if (v.kind == Viewer.Kind.USER && v.token == null) {
                    PlexAccount.HomeUser u = account().userAccess(accountToken(), v.plexUser, pin, text("machineId"));
                    v.name = u.name;
                    v.token = u.token;
                }
            } catch (PlexAccount.PinException e) {
                ask = !e.wrong;
                error = e.getMessage();
            } catch (IOException | RuntimeException e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                log("Plex user: " + error);
            }
            boolean first = ask;
            String text = error;
            ui(() -> {
                if (v != viewer) return;
                if (first) askPin.run();
                else done.result(text == null, text);
            });
        });
    }

    /** Opens the profile switcher of Kiosk Satellite, which also asks for the PIN of a profile. */
    void switchUser() {
        host.executeCommand("openKioskLink", Collections.singletonMap("url", "ks://users"), (ok, data, error) -> {
            if (!ok) log("Profile switcher: " + error);
        });
    }

    PlexAccount account() {
        return new PlexAccount("https://plex.tv", text("clientId"));
    }

    /** Installations from before 0.2 only have the token for the server, which for the owner often works here too. */
    private String accountToken() {
        String t = text("accountToken");
        return t.isEmpty() ? text("token") : t;
    }

    private void settingsEvent(String event, Map<String, Object> payload) {
        String run = String.valueOf(payload.get("run"));
        if ("settings.button".equals(event) && "signIn".equals(payload.get("id"))) {
            signInRun = run;
            background(() -> signInFromSettings(run));
        } else if ("settings.cancel".equals(event)) {
            if (run.equals(signInRun)) signInRun = null;
        } else if ("settings.choices".equals(event) && ("people.plexUser".equals(payload.get("key"))
                || "guestUser".equals(payload.get("key")))) {
            background(() -> listPlexUsers(run));
        }
    }

    private void listPlexUsers(String run) {
        try {
            if (accountToken().isEmpty()) {
                throw new IOException(T.s("Zuerst unten mit Plex anmelden", "Sign in with Plex below first"));
            }
            List<PlexAccount.HomeUser> users = account().homeUsers(accountToken());
            if (users.isEmpty()) throw new IOException(T.s("Dieses Konto hat kein Plex Home", "This account has no Plex Home"));
            List<String> ids = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (PlexAccount.HomeUser u : users) {
                ids.add(u.id);
                String name = u.name + (u.pin ? " (PIN)" : "");
                names.add(name.substring(0, Math.min(name.length(), 80)));
            }
            host.setSettingChoices("people.plexUser", ids.toArray(new String[0]), names.toArray(new String[0]));
            ids.add(0, Viewer.NONE);
            names.add(0, T.s("Keine Videos", "No videos"));
            host.setSettingChoices("guestUser", ids.toArray(new String[0]), names.toArray(new String[0]));
            host.setupResult(run, "success", T.s("Gefunden: ", "Found: ") + users.size());
        } catch (IOException e) {
            boolean refused = e instanceof PlexHttp.StatusException && ((PlexHttp.StatusException) e).code < 500;
            log("Plex users: " + e.getMessage());
            host.setupResult(run, "error", refused ? T.s("Bitte unten einmal neu mit Plex anmelden",
                "Please sign in with Plex again below") : String.valueOf(e.getMessage()));
        }
    }

    private void signInFromSettings(String run) {
        try {
            PlexAccount.Choice c = signIn("", code -> { }, (code, left) -> showCode(run, code),
                () -> run.equals(signInRun));
            if (c == null) return;
            signedIn(c);
            host.setupResult(run, "success", T.s("Angemeldet an ", "Signed in to ") + c.name);
            ui(() -> updateViewer(true));
        } catch (IOException e) {
            log("Sign-in failed: " + e.getMessage());
            host.setupResult(run, "error", String.valueOf(e.getMessage()));
        } finally {
            if (run.equals(signInRun)) signInRun = null;
        }
    }

    private boolean showCode(String run, String code) {
        String text = T.s("Code auf plex.tv/link eingeben: ", "Enter this code at plex.tv/link: ") + code;
        try {
            return host.setupResult(run, "running", text, "https://plex.tv/link", T.s("plex.tv/link öffnen", "Open plex.tv/link"));
        } catch (UnsupportedOperationException | LinkageError e) {
            // Older Kiosk Satellite versions show no link.
            return host.setupResult(run, "running", text);
        }
    }

    interface Code {
        void show(String code);
    }

    interface Waiting {
        /** Called every few seconds. Returns false when nobody waits any more. */
        boolean still(String code, long secondsLeft);
    }

    interface Alive {
        boolean yes();
    }

    /** The whole sign-in with a code. Runs on a background thread and returns null when it was given up. */
    PlexAccount.Choice signIn(String wantedUrl, Code show, Waiting waiting, Alive alive) throws IOException {
        PlexAccount account = account();
        PlexAccount.Pin pin = account.createPin();
        show.show(pin.code);
        long end = System.currentTimeMillis() + pin.expiresIn * 1000L;
        while (alive.yes() && !stopped) {
            long left = (end - System.currentTimeMillis()) / 1000;
            if (left <= 0) throw new IOException(T.s("Der Code ist abgelaufen", "The code expired"));
            if (!waiting.still(pin.code, left)) return null;
            String token = null;
            try {
                Thread.sleep(2000);
                token = account.poll(pin);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (PlexHttp.StatusException e) {
                throw e;
            } catch (IOException e) {
                // A short network problem. The next round asks again.
            }
            if (token != null) return alive.yes() ? account.findServer(token, cleanUrl(wantedUrl)) : null;
        }
        return null;
    }

    // Parental lock

    /** Whether this person may watch now. Adults can be left out of the lock. */
    boolean allowed(Viewer v) {
        return allowed() || !v.locks;
    }

    boolean allowed() {
        return !Boolean.FALSE.equals(settings.get("videoAllowed"));
    }

    private void lockChanged() {
        if (playback != null && !allowed(playback.viewer())) stopPlayback();
        publishAllowed();
        if (playback == null) publishState("ready", "");
        if (view != null && viewer.locks) view.restart();
        log(allowed() ? "Video allowed" : "Video locked");
    }

    /** Either way of the switch ends a countdown. */
    private void allow(boolean on) {
        boolean before = allowed();
        Map<String, Object> values = new HashMap<>();
        values.put("videoAllowed", on);
        values.put("lockAt", "");
        save(values);
        ui(() -> {
            countdown.cancel();
            showCountdown();
        });
        if (before == on) publishAllowed();
        else ui(this::lockChanged);
    }

    /** Home Assistant asked for the lock in some minutes. 0 calls a countdown off and leaves the switch alone. */
    private void lockIn(double minutes) {
        publishedMinutes = -1;
        long ms = Math.round(Math.max(0, Math.min(minutes, Countdown.MAX_MINUTES)) * 60_000);
        if (ms > 0 && allowed()) {
            save(Collections.singletonMap("lockAt", Long.toString(System.currentTimeMillis() + ms)));
            countdown.start(ms, SystemClock.elapsedRealtime());
            log("Lock in " + Math.round(minutes) + " min");
            tick(++ticks);
        } else {
            save(Collections.singletonMap("lockAt", ""));
            countdown.cancel();
            showCountdown();
        }
    }

    /** A restart neither calls a countdown off nor starts it over. */
    private void resumeCountdown() {
        long at = 0;
        try {
            at = Long.parseLong(text("lockAt"));
        } catch (NumberFormatException e) {
            // No countdown.
        }
        if (at > 0 && allowed()) {
            countdown.start(Math.max(0, at - System.currentTimeMillis()), SystemClock.elapsedRealtime());
            tick(++ticks);
        } else {
            showCountdown();
        }
    }

    /** Once a second while a countdown runs. */
    private void tick(int id) {
        if (id != ticks || !countdown.running()) return;
        if (countdown.due(SystemClock.elapsedRealtime())) {
            allow(false);
            return;
        }
        later(() -> tick(id), 1000);
        showCountdown();
    }

    private void showCountdown() {
        long now = SystemClock.elapsedRealtime();
        int minutes = countdown.minutes(now);
        if (minutes != publishedMinutes) {
            publishedMinutes = minutes;
            Map<String, Object> about = new HashMap<>();
            about.put("min", 0);
            about.put("max", Countdown.MAX_MINUTES);
            about.put("step", 1);
            about.put("unit", "min");
            about.put("mode", "box");
            entity(() -> host.publishNumber(LOCK_IN, T.s("Video sperren in", "Lock videos in"), about, (double) minutes));
        }
        if (playback == null) return;
        boolean counts = countdown.running() && playback.viewer().locks;
        playback.lockNotice(counts ? countdown.text(now) : null, counts && countdown.alert(now));
    }

    private void publishAllowed() {
        entity(() -> host.publishSwitch(SWITCH, T.s("Video erlaubt", "Video allowed"), allowed()));
    }

    private void musicState(Map<?, ?> player) {
        boolean playing = Boolean.TRUE.equals(player.get("playing"));
        ui(() -> {
            if (flag("pauseMusic")) music.music(playing, SystemClock.elapsedRealtime());
        });
    }

    void publishState(String state, String title) {
        if (flag("pauseMusic")) {
            if ("playing".equals(state) || "loading".equals(state)) music.videoPlays(SystemClock.elapsedRealtime());
            else music.videoPaused();
        }
        String shown = "ready".equals(state) && !allowed(viewer) ? "locked" : state;
        entity(() -> host.publishTextSensor("video_state", T.s("Video Status", "Video state"), shown));
        String visible = flag("publishTitle") ? title : "";
        entity(() -> host.publishTextSensor("video_title", T.s("Video Titel", "Video title"),
            visible.substring(0, Math.min(visible.length(), 250))));
    }

    /** A problem with Home Assistant must never stop the video. */
    private void entity(Runnable publish) {
        try {
            publish.run();
        } catch (RuntimeException | LinkageError e) {
            log("Home Assistant entity: " + e.getMessage());
        }
    }

    // Playback

    /** @param item with its tracks, as {@link PlexServer#details} returns it */
    void play(Context context, Item item, long fromMs) {
        if (!mayStart()) return;
        touched();
        Playback p = new Playback(this, context, item, viewer);
        show(p);
        p.load(fromMs);
    }

    /** Episodes that started by themselves since somebody last touched the player. */
    private int inARow;

    void touched() {
        inARow = 0;
    }

    boolean mayGoOn() {
        Object after = settings.get("askAfter");
        return inARow < (after instanceof Number ? ((Number) after).intValue() : 3);
    }

    void playNext(Playback p, boolean byHand) {
        if (playback != p || p.next == null) return;
        // The kiosk user may have changed meanwhile. The show goes on for whoever started it.
        if (!allowed(p.viewer)) {
            stopPlayback();
            return;
        }
        inARow = byHand ? 0 : inARow + 1;
        p.done();
        Item next = p.next;
        p.release();
        Playback follow = new Playback(this, p.context, next, p.viewer);
        follow.plan.quality = p.plan.quality;
        show(follow);
        follow.load(next.watched ? 0 : next.resumeMs);
    }

    void play(YouTube.Video video) {
        if (mayStart()) show(new YouTubePlayer(this, video));
    }

    private boolean mayStart() {
        if (!allowed(viewer)) {
            if (view != null) view.restart();
            return false;
        }
        if (playback != null) playback.release();
        return true;
    }

    private void show(Running p) {
        playback = p;
        countdown.remind(SystemClock.elapsedRealtime());
        host.showOverlay(OVERLAY, OverlaySpec.fullScreen().layer(OverlaySpec.LAYER_VIEWS)
            .enter(OverlaySpec.FADE).exit(OverlaySpec.FADE), new OverlayFactory() {
                @Override public View create(Context context, KsTheme theme) {
                    return p.createView(context, theme);
                }

                @Override public void onDestroy(View v) {
                    p.destroyView(v);
                }
            });
    }

    void stopPlayback() {
        if (playback == null) return;
        Running p = playback;
        playback = null;
        p.release();
        host.hideOverlay(OVERLAY);
        music.videoClosed(flag("pauseMusic") && flag("resumeMusic"), SystemClock.elapsedRealtime());
        publishState("ready", "");
        if (view != null && p instanceof Playback && p.viewer() == viewer) view.played(((Playback) p).item);
    }

    /** Leaves the player and the library, like the X of every Kiosk Satellite view. */
    void closeAll() {
        stopPlayback();
        if (view != null) view.close();
    }

    boolean isPlaying(Playback p) {
        return playback == p;
    }

    // Helpers

    String text(String key) {
        Object v = settings.get(key);
        return v == null ? "" : v.toString().trim();
    }

    boolean flag(String key) {
        return !Boolean.FALSE.equals(settings.get(key));
    }

    /** For settings that are off unless somebody turns them on. */
    boolean on(String key) {
        return Boolean.TRUE.equals(settings.get(key));
    }

    synchronized void save(Map<String, Object> values) {
        Map<String, Object> next = new HashMap<>(settings);
        next.putAll(values);
        settings = next;
        host.updateSettings(values);
    }

    void log(String message) {
        try {
            host.log(message);
        } catch (RuntimeException ignored) {
            // The host is gone once the plugin stopped.
        }
    }

    /** An exception on the main thread would end Kiosk Satellite, so nothing of this plugin runs there unguarded. */
    void guard(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | LinkageError e) {
            StackTraceElement[] at = e.getStackTrace();
            log("Error: " + e + (at.length > 0 ? " at " + at[0] : ""));
        }
    }

    void ui(Runnable work) {
        later(work, 0);
    }

    void later(Runnable work, long delayMs) {
        main.postDelayed(() -> {
            if (!stopped) guard(work);
        }, delayMs);
    }

    void onClick(View v, Runnable action) {
        v.setOnClickListener(x -> guard(action));
    }

    void background(Runnable work) {
        run(io, work);
    }

    void inOrder(Runnable work) {
        run(reports, work);
    }

    private void run(ExecutorService on, Runnable work) {
        try {
            on.execute(() -> guard(work));
        } catch (RejectedExecutionException ignored) {
            // The plugin is stopping.
        }
    }

    interface Fetch<R> {
        R get(PlexServer server) throws IOException;
    }

    interface Done<R> {
        /** Exactly one of the two is set. */
        void result(R value, String error);
    }

    /** Asks the server in the background and answers on the main thread. */
    <R> void fetch(Fetch<R> work, Done<R> done) {
        Viewer v = viewer;
        // What was asked for one person is never shown to the next.
        fetch(v, work, (value, error) -> {
            if (v == viewer) done.result(value, error);
        });
    }

    <R> void fetch(Viewer who, Fetch<R> work, Done<R> done) {
        background(() -> {
            R value = null;
            String error = null;
            try {
                value = work.get(server(who));
            } catch (IOException | RuntimeException e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                log("Plex: " + error);
            }
            R v = value;
            String text = error;
            ui(() -> done.result(v, text));
        });
    }

    private static Object youtubeSettings(Map<String, Object> s) {
        return Arrays.asList(s.get("youtube"), s.get("hideShorts"), s.get("googleClientId"), s.get("googleClientSecret"));
    }

    /** Whether the active person may use a Google account here. Children and guests never do. */
    boolean googleOffered() {
        return google.configured() && viewer.googleAccount() != null;
    }

    boolean googleSignedIn() {
        String who = viewer.googleAccount();
        return who != null && google.signedIn(who);
    }

    String googleName() {
        return google.name(viewer.googleAccount());
    }

    /** What the account adds to the YouTube tab. */
    static final class Account {
        List<YouTube.Video> fresh;
        List<Google.Collection> channels;
        List<Google.Collection> playlists;
    }

    interface Ask<R> {
        R get(String account) throws IOException;
    }

    /** Asks with the Google account of the active person and answers on the main thread. */
    <R> void google(Ask<R> work, Done<R> done) {
        Viewer v = viewer;
        String who = v.googleAccount();
        if (who == null) return;
        background(() -> {
            R value = null;
            String error = null;
            try {
                value = work.get(who);
            } catch (IOException | RuntimeException e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                log("Google: " + error);
            }
            R result = value;
            String text = error;
            ui(() -> {
                if (v == viewer) done.result(result, text);
            });
        });
    }

    void googleAccount(Done<Account> done) {
        boolean hideShorts = flag("hideShorts");
        google(who -> {
            Account a = new Account();
            a.channels = google.subscriptions(who);
            a.playlists = google.playlists(who);
            a.fresh = youtube.newest(a.channels, hideShorts, 40);
            return a;
        }, done);
    }

    void googleSearch(String text, Done<List<YouTube.Video>> done) {
        google(who -> google.search(who, text), done);
    }

    void googlePlaylist(String id, Done<List<YouTube.Video>> done) {
        google(who -> google.playlist(who, id), done);
    }

    void youtubeChannel(String id, Done<List<YouTube.Video>> done) {
        boolean hideShorts = flag("hideShorts");
        google(who -> youtube.videos(YouTube.feed(id), hideShorts), done);
    }

    void googleSignOut(Done<Boolean> done) {
        google(who -> {
            google.signOut(who);
            return true;
        }, done);
    }

    /** The whole sign-in with a code. Answers false when it was given up. */
    void googleSignIn(Code show, Alive alive, Done<Boolean> done) {
        google(who -> {
            Google.Code code = google.start();
            show.show(code.user);
            long end = System.currentTimeMillis() + code.expiresIn * 1000;
            while (alive.yes() && !stopped) {
                if (System.currentTimeMillis() > end) throw new IOException(T.s("Der Code ist abgelaufen", "The code expired"));
                try {
                    Thread.sleep(code.interval * 1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                if (alive.yes() && google.poll(code, who)) return true;
            }
            return false;
        }, done);
    }

    /** Whether the YouTube tab has anything to show. */
    boolean youtubeShown() {
        return googleOffered() || !youtubeSources().isEmpty();
    }

    List<YouTube.Source> youtubeSources() {
        return YouTube.sources(settings.get("youtube"), viewer);
    }

    /** Reads all feeds at once and answers on the main thread in the order of the settings. */
    void youtube(Done<List<YouTube.Shelf>> done) {
        Viewer v = viewer;
        List<YouTube.Source> sources = youtubeSources();
        boolean hideShorts = flag("hideShorts");
        YouTube.Shelf[] shelves = new YouTube.Shelf[sources.size()];
        if (shelves.length == 0) {
            done.result(Collections.emptyList(), null);
            return;
        }
        AtomicInteger left = new AtomicInteger(shelves.length);
        for (int i = 0; i < shelves.length; i++) {
            int at = i;
            background(() -> {
                shelves[at] = youtube.shelf(sources.get(at), hideShorts);
                if (left.decrementAndGet() > 0) return;
                ui(() -> {
                    if (v == viewer) done.result(Arrays.asList(shelves), null);
                });
            });
        }
    }

    boolean signedIn() {
        return !text("token").isEmpty() && !text("serverUrl").isEmpty();
    }

    static String cleanUrl(String url) throws IOException {
        String u = url;
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (!u.isEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) {
            throw new IOException(T.s("Die Serveradresse muss mit http:// oder https:// beginnen",
                "The server address must start with http:// or https://"));
        }
        return u;
    }

    /** Runs on a background thread. Checks once per session that the address still belongs to the same server. */
    PlexServer server(Viewer who) throws IOException {
        String token = who.kind == Viewer.Kind.ACCOUNT ? text("token") : who.kind == Viewer.Kind.USER ? who.token : null;
        if (token == null) throw new IOException(T.s("Kein Zugang zu Plex", "No access to Plex"));
        String url = cleanUrl(text("serverUrl"));
        if (!verified) {
            String id = PlexAccount.identity(url, text("clientId"));
            if (id == null) throw new IOException(T.s("Der Plex-Server antwortet nicht", "The Plex server does not answer"));
            String known = text("machineId");
            if (!known.isEmpty() && !known.equals(id)) {
                throw new IOException(T.s("Unter dieser Adresse antwortet ein anderer Server. Bitte neu anmelden.",
                    "Another server answers at this address. Please sign in again."));
            }
            if (known.isEmpty()) save(Collections.singletonMap("machineId", id));
            verified = true;
        }
        return new PlexServer(url, token, text("clientId"));
    }

    /** The saved list of people stays as it is. */
    void signedIn(PlexAccount.Choice c) {
        Map<String, Object> v = new HashMap<>();
        v.put("serverUrl", c.url);
        v.put("token", c.token);
        v.put("accountToken", c.accountToken);
        v.put("machineId", c.machineId);
        save(v);
        verified = true;
    }
}
