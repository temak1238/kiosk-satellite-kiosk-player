// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.PluginHost;

/** Feasibility test. Finds out whether Plex video plays well inside a Kiosk Satellite plugin view. */
public final class VideoTestPlugin implements KioskPlugin {
    final Handler main = new Handler(Looper.getMainLooper());
    PluginHost host;
    Report report;
    private ExecutorService io;
    /** Progress reports go one by one, so "stopped" cannot overtake "playing". */
    private ExecutorService reports;
    private volatile Map<String, Object> settings = Collections.emptyMap();
    private volatile boolean verified;
    /** The view on screen. Main thread only. */
    TestView view;

    @Override
    public void start(PluginHost host, Map<String, Object> settings) {
        this.host = host;
        this.settings = new HashMap<>(settings);
        report = new Report(host);
        io = Executors.newCachedThreadPool();
        reports = Executors.newSingleThreadExecutor();
        if (text("clientId").isEmpty()) save(Collections.singletonMap("clientId", UUID.randomUUID().toString()));
        for (String e : new String[] {"screensaver.state", "voice.state", "wakeword.detected"}) {
            try {
                host.subscribe(e);
            } catch (RuntimeException ex) {
                report.add("Event " + e + " unavailable: " + ex.getMessage());
            }
        }
        host.registerView("player", new TestView.Factory(this));
    }

    @Override
    public void configure(Map<String, Object> settings) {
        this.settings = new HashMap<>(settings);
        verified = false;
        main.post(() -> {
            if (view != null) view.settingsChanged();
        });
    }

    @Override
    public void execute(String command, Map<String, Object> arguments) {}

    @Override
    public void onEvent(String event, Map<String, Object> payload) {
        main.post(() -> {
            if (view != null) view.kioskEvent(event, payload);
        });
    }

    @Override
    public void stop() {
        main.post(() -> {
            if (view != null) view.dispose();
            // After dispose, so the last "stopped" report and the end of a conversion still go out.
            if (io != null) io.shutdown();
            if (reports != null) reports.shutdown();
        });
    }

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

    void background(Runnable work) {
        run(io, work);
    }

    void inOrder(Runnable work) {
        run(reports, work);
    }

    private static void run(ExecutorService on, Runnable work) {
        try {
            on.execute(work);
        } catch (RejectedExecutionException ignored) {
            // The plugin is stopping.
        }
    }

    void command(String name) {
        try {
            host.executeCommand(name, Collections.emptyMap(), (ok, data, error) -> {
                if (!ok) report.add(name + ": " + error);
            });
        } catch (RuntimeException e) {
            report.add(name + ": " + e.getMessage());
        }
    }

    boolean signedIn() {
        return !text("token").isEmpty() && !text("serverUrl").isEmpty();
    }

    static String cleanUrl(String url) throws IOException {
        String u = url;
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (!u.isEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) {
            throw new IOException(T.s("Serveradresse muss mit http:// oder https:// beginnen",
                "The server address must start with http:// or https://"));
        }
        return u;
    }

    /** Runs on a background thread. Checks once per session that the address still belongs to the same server. */
    PlexServer server() throws IOException {
        String url = cleanUrl(text("serverUrl"));
        if (!verified) {
            String id = PlexAccount.identity(url, text("clientId"));
            if (id == null) {
                throw new IOException(T.s("Plex-Server antwortet nicht: ", "The Plex server does not answer: ") + url);
            }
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
