// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.OverlayFactory;
import me.jxl.kiosk.plugins.OverlaySpec;
import me.jxl.kiosk.plugins.PluginHost;

/** Entry point: settings, background work, the parental lock, Home Assistant entities and the running playback. */
public final class VideoPlugin implements KioskPlugin {
    private static final String SWITCH = "video_allowed";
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

    // Main thread only.
    BrowseView view;
    private Playback playback;

    @Override
    public void start(PluginHost host, Map<String, Object> settings) {
        this.host = host;
        this.settings = new HashMap<>(settings);
        io = Executors.newCachedThreadPool();
        reports = Executors.newSingleThreadExecutor();
        images = new Images(this);
        if (text("clientId").isEmpty()) save(Collections.singletonMap("clientId", UUID.randomUUID().toString()));
        for (String e : new String[] {"screensaver.state", "screen.state", "voice.state"}) host.subscribe(e);
        host.registerView("library", new BrowseView.Factory(this));
        publishAllowed();
        publishState("ready", "");
    }

    @Override
    public void configure(Map<String, Object> settings) {
        String account = text("serverUrl") + text("token");
        Map<String, Object> next = new HashMap<>(settings);
        // The settings page never shows the lock. Only Home Assistant changes it, whatever else arrives here.
        boolean allowed = allowed();
        boolean tampered = allowed == Boolean.FALSE.equals(next.put("videoAllowed", allowed));
        this.settings = next;
        if (tampered) host.updateSettings(Collections.singletonMap("videoAllowed", allowed));
        verified = false;
        boolean accountChanged = !account.equals(text("serverUrl") + text("token"));
        ui(() -> {
            if (accountChanged && view != null) view.restart();
        });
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
            boolean on = Boolean.TRUE.equals(payload.get("on"));
            boolean before = allowed();
            save(Collections.singletonMap("videoAllowed", on));
            if (before == on) publishAllowed();
            else ui(this::lockChanged);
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
            // After the release, so the last progress report and the end of a conversion still go out.
            io.shutdown();
            reports.shutdown();
        });
    }

    // Parental lock

    boolean allowed() {
        return !Boolean.FALSE.equals(settings.get("videoAllowed"));
    }

    private void lockChanged() {
        if (!allowed()) stopPlayback();
        publishAllowed();
        if (playback == null) publishState(allowed() ? "ready" : "locked", "");
        if (view != null) view.restart();
        log(allowed() ? "Video allowed" : "Video locked");
    }

    private void publishAllowed() {
        entity(() -> host.publishSwitch(SWITCH, T.s("Video erlaubt", "Video allowed"), allowed()));
    }

    void publishState(String state, String title) {
        String shown = "ready".equals(state) && !allowed() ? "locked" : state;
        entity(() -> host.publishTextSensor("video_state", T.s("Video Status", "Video state"), shown));
        String visible = flag("publishTitle") ? title : "";
        entity(() -> host.publishTextSensor("video_title", T.s("Video Titel", "Video title"),
            visible.substring(0, Math.min(visible.length(), 250))));
    }

    /** A problem with Home Assistant must never stop the video. */
    private void entity(Runnable publish) {
        try {
            publish.run();
        } catch (RuntimeException e) {
            log("Home Assistant entity: " + e.getMessage());
        }
    }

    // Playback

    /** @param item with its tracks, as {@link PlexServer#details} returns it */
    void play(Context context, Item item, long fromMs) {
        if (!allowed()) {
            if (view != null) view.restart();
            return;
        }
        if (playback != null) playback.release();
        Playback p = new Playback(this, context, item);
        playback = p;
        host.showOverlay(OVERLAY, OverlaySpec.fullScreen().layer(OverlaySpec.LAYER_VIEWS)
            .enter(OverlaySpec.FADE).exit(OverlaySpec.FADE), new OverlayFactory() {
                @Override public View create(Context context, KsTheme theme) {
                    return new PlayerView(context, VideoPlugin.this, theme, p);
                }

                @Override public void onDestroy(View v) {
                    ((PlayerView) v).detach();
                }
            });
        p.load(fromMs);
    }

    void stopPlayback() {
        if (playback == null) return;
        Playback p = playback;
        playback = null;
        p.release();
        host.hideOverlay(OVERLAY);
        publishState("ready", "");
        if (view != null) view.played(p.item);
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
        background(() -> {
            R value = null;
            String error = null;
            try {
                value = work.get(server());
            } catch (IOException | RuntimeException e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                log("Plex: " + error);
            }
            R v = value;
            String text = error;
            ui(() -> done.result(v, text));
        });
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
    PlexServer server() throws IOException {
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
        return new PlexServer(url, text("token"), text("clientId"));
    }

    void signedIn(PlexAccount.Choice c) {
        Map<String, Object> v = new HashMap<>();
        v.put("serverUrl", c.url);
        v.put("token", c.token);
        v.put("machineId", c.machineId);
        save(v);
        verified = true;
    }
}
