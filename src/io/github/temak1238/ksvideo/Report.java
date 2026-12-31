// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;
import me.jxl.kiosk.plugins.PluginHost;

/** The test log, shown in the Report tab and copied to the Kiosk Satellite log. */
final class Report {
    private final Deque<String> lines = new ArrayDeque<>();
    private final PluginHost host;
    private Runnable listener;

    Report(PluginHost host) {
        this.host = host;
    }

    void add(String text) {
        Runnable l;
        synchronized (this) {
            if (lines.size() >= 300) lines.removeFirst();
            lines.addLast(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()) + "  " + text);
            l = listener;
        }
        try {
            host.log(text);
        } catch (RuntimeException ignored) {
            // The host is gone once the plugin stopped.
        }
        if (l != null) l.run();
    }

    synchronized void listen(Runnable listener) {
        this.listener = listener;
    }

    synchronized String text() {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append('\n');
        return sb.toString();
    }
}
