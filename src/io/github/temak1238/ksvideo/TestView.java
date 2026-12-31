// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.KsViewContext;
import me.jxl.kiosk.plugins.KsViewHeader;
import me.jxl.kiosk.plugins.PluginViewFactory;

/** Sign-in, title list, choice of playback mode and the report. Everything here runs on the main thread. */
final class TestView extends FrameLayout {
    static final class Factory implements PluginViewFactory {
        private final VideoTestPlugin plugin;

        Factory(VideoTestPlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public View create(Context context, KsTheme theme, KsViewContext viewContext) {
            if (plugin.view != null) plugin.view.dispose();
            plugin.view = new TestView(context, plugin, theme, viewContext);
            return plugin.view;
        }

        @Override
        public void onThemeChanged(View view, KsTheme theme) {
            ((TestView) view).restyle(theme);
        }

        @Override
        public void onLayoutChanged(View view, KsViewContext viewContext) {
            ((TestView) view).inset();
        }

        @Override
        public void onTabSelected(View view, String tabId) {
            ((TestView) view).tab(tabId);
        }

        @Override
        public boolean onBack(View view) {
            return ((TestView) view).back();
        }

        @Override
        public void onHide(View view) {
            ((TestView) view).stopPlayback();
        }

        @Override
        public void onDestroy(View view) {
            ((TestView) view).dispose();
        }
    }

    private final VideoTestPlugin plugin;
    private final KsViewContext shell;
    private KsTheme theme;
    private PlayerPane player;
    private List<PlexServer.Shelf> shelves;
    private PlexServer.Item chosen;
    private String tab = "library";
    private boolean disposed;
    /** Rises with every new screen, so late answers do not replace what the user opened since. */
    private int screen;
    private int signIn;

    private TestView(Context context, VideoTestPlugin plugin, KsTheme theme, KsViewContext shell) {
        super(context);
        this.plugin = plugin;
        this.shell = shell;
        this.theme = theme;
        plugin.report.listen(() -> plugin.main.post(() -> {
            if (!disposed && "report".equals(tab) && player == null) showReport();
        }));
        home();
    }

    private void restyle(KsTheme theme) {
        this.theme = theme;
        if (player == null && signIn == 0) refresh();
    }

    private void refresh() {
        if ("report".equals(tab)) showReport();
        else if (chosen != null) showChoice(chosen);
        else if (shelves != null && plugin.signedIn()) showList();
        else home();
    }

    private void inset() {
        if (player == null && getChildCount() > 0) getChildAt(0).setPadding(pad(), top(), pad(), 0);
    }

    private int pad() {
        return theme.px(theme.inset());
    }

    private int top() {
        return theme.px(shell.headerInsetDp() + 8);
    }

    private void tab(String id) {
        if (player != null) return;
        signIn = 0;
        tab = id;
        chosen = null;
        refresh();
    }

    void settingsChanged() {
        if (disposed || player != null) return;
        shelves = null;
        chosen = null;
        signIn = 0;
        refresh();
    }

    void kioskEvent(String event, Map<String, Object> payload) {
        if (player != null) player.kioskEvent(event, payload);
    }

    private boolean back() {
        if (player != null) {
            stopPlayback();
            return true;
        }
        if (chosen != null) {
            chosen = null;
            refresh();
            return true;
        }
        return false;
    }

    // Screens

    private LinearLayout page(String trail, boolean canGoBack) {
        screen++;
        removeAllViews();
        ScrollView scroll = new ScrollView(getContext());
        scroll.setBackgroundColor(theme.groundColor());
        scroll.setClipToPadding(false);
        scroll.setPadding(pad(), top(), pad(), 0);
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(0, 0, 0, theme.px(32));
        scroll.addView(column, new ViewGroup.LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));
        KsViewHeader h = KsViewHeader.create().trail(clip(trail)).canGoBack(canGoBack);
        if (canGoBack) h.clearTabs();
        else h.addTab("library", T.s("Mediathek", "Library"), "mdi:movie-open-play")
            .addTab("report", T.s("Bericht", "Report"), "mdi:text-box-outline").activeTab(tab);
        shell.setHeader(h);
        return column;
    }

    /** Kiosk Satellite refuses a header text over 40 characters and would stop the plugin. */
    static String clip(String text) {
        String t = text == null ? "" : text.trim();
        return t.length() <= 40 ? t : t.substring(0, 39).trim() + "…";
    }

    private TextView label(LinearLayout to, String text, float sp, int weight, String role, int topDp) {
        TextView v = new TextView(getContext());
        v.setText(text);
        theme.styleText(v, sp, weight, role);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = theme.px(topDp);
        to.addView(v, lp);
        return v;
    }

    private void button(LinearLayout to, String text, boolean filled, Runnable action) {
        TextView v = new TextView(getContext());
        v.setText(text);
        v.setGravity(Gravity.CENTER);
        theme.stylePill(v, filled);
        v.setMinHeight(theme.px(48));
        v.setOnClickListener(x -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = theme.px(12);
        to.addView(v, lp);
    }

    private void home() {
        if (!plugin.signedIn()) {
            LinearLayout c = page(null, false);
            label(c, T.s("Nicht angemeldet", "Not signed in"), 22, 600, "onSurface", 8);
            label(c, T.s("Du gibst den Code am Handy oder PC ein. Dein Plex-Passwort sieht der Kiosk nie.",
                "You enter the code on your phone or computer. The kiosk never sees your Plex password."),
                16, 400, "onSurfaceVariant", 8);
            button(c, T.s("Mit Plex anmelden", "Sign in with Plex"), true, this::startSignIn);
            return;
        }
        LinearLayout c = page(null, false);
        label(c, T.s("Lade Mediathek …", "Loading library …"), 18, 400, "onSurfaceVariant", 8);
        int at = screen;
        plugin.background(() -> {
            try {
                PlexServer server = plugin.server();
                List<PlexServer.Shelf> list = server.shelves();
                plugin.main.post(() -> {
                    if (disposed || at != screen) return;
                    shelves = list;
                    showList();
                });
            } catch (IOException | RuntimeException e) {
                plugin.report.add("Library failed: " + e.getMessage());
                plugin.main.post(() -> {
                    if (!disposed && at == screen) failure(e.getMessage(), this::home);
                });
            }
        });
    }

    private void failure(String message, Runnable retry) {
        LinearLayout c = page(null, false);
        label(c, T.s("Das hat nicht geklappt", "That did not work"), 22, 600, "onSurface", 8);
        label(c, String.valueOf(message), 16, 400, "error", 8);
        button(c, T.s("Nochmal versuchen", "Try again"), true, retry);
        if (plugin.signedIn()) button(c, T.s("Neu anmelden", "Sign in again"), false, this::startSignIn);
    }

    private void startSignIn() {
        LinearLayout c = page(null, false);
        TextView title = label(c, T.s("Code wird geholt …", "Getting a code …"), 18, 400, "onSurfaceVariant", 8);
        TextView code = label(c, "", 56, 600, "primary", 16);
        int at = screen;
        signIn = at;
        String clientId = plugin.text("clientId");
        String wanted = plugin.signedIn() ? "" : plugin.text("serverUrl");
        plugin.background(() -> {
            try {
                PlexAccount account = new PlexAccount("https://plex.tv", clientId);
                PlexAccount.Pin pin = account.createPin();
                plugin.main.post(() -> {
                    if (disposed || at != screen) return;
                    title.setText(T.s("Am Handy oder PC plex.tv/link öffnen und diesen Code eingeben:",
                        "Open plex.tv/link on your phone or computer and enter this code:"));
                    code.setText(pin.code);
                });
                long end = System.currentTimeMillis() + pin.expiresIn * 1000L;
                String token = null;
                while (token == null) {
                    Thread.sleep(2000);
                    if (disposed || at != screen) return;
                    if (System.currentTimeMillis() > end) {
                        throw new IOException(T.s("Der Code ist abgelaufen", "The code expired"));
                    }
                    try {
                        token = account.poll(pin);
                    } catch (PlexHttp.StatusException e) {
                        throw e;
                    } catch (IOException e) {
                        // A short network problem. The next round asks again.
                    }
                }
                plugin.main.post(() -> {
                    if (!disposed && at == screen) {
                        code.setText("");
                        title.setText(T.s("Angemeldet, suche Server …", "Signed in, looking for the server …"));
                    }
                });
                PlexAccount.Choice choice = account.findServer(token, VideoTestPlugin.cleanUrl(wanted));
                if (disposed || at != screen) return;
                plugin.signedIn(choice);
                plugin.report.add("Signed in, connection: "
                    + (choice.url.startsWith("https") ? "https" : "http"));
                plugin.main.post(() -> {
                    if (disposed || at != screen) return;
                    signIn = 0;
                    shelves = null;
                    home();
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException e) {
                plugin.report.add("Sign-in failed: " + e.getMessage());
                plugin.main.post(() -> {
                    if (disposed || at != screen) return;
                    signIn = 0;
                    failure(e.getMessage(), this::startSignIn);
                });
            }
        });
    }

    private void showList() {
        LinearLayout c = page(null, false);
        if (shelves.isEmpty()) label(c, T.s("Keine Filme oder Serien gefunden", "No movies or shows found"),
            18, 400, "onSurfaceVariant", 8);
        for (PlexServer.Shelf shelf : shelves) {
            label(c, shelf.title, 20, 600, "onSurface", 20);
            for (PlexServer.Item item : shelf.items) {
                LinearLayout row = new LinearLayout(getContext());
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(theme.tappableRow(false));
                row.setPadding(theme.px(16), theme.px(10), theme.px(16), theme.px(10));
                label(row, item.title, 17, 500, "onSurface", 0);
                label(row, item.tech(), 13, 400, "onSurfaceVariant", 2);
                row.setOnClickListener(v -> showChoice(item));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = theme.px(8);
                c.addView(row, lp);
            }
        }
    }

    private void showChoice(PlexServer.Item item) {
        chosen = item;
        LinearLayout c = page(item.title, true);
        label(c, item.title, 24, 600, "onSurface", 8);
        label(c, item.tech(), 15, 400, "onSurfaceVariant", 4);
        label(c, plugin.flag("reportProgress")
                ? T.s("Plex merkt sich, wie weit du geschaut hast.", "Plex remembers how far you watched.")
                : T.s("Der Test ändert deinen Plex-Fortschritt nicht.", "The test does not change your Plex progress."),
            14, 400, "onSurfaceVariant", 4);
        button(c, T.s("1. Original direkt abspielen", "1. Play the original directly"), true, () -> play(item, null));
        for (PlexServer.Quality q : PlexServer.QUALITIES) {
            button(c, T.s("2. Umgewandelt: ", "2. Converted: ") + q.label, false, () -> play(item, q));
        }
    }

    private void showReport() {
        LinearLayout c = page(null, false);
        label(c, T.s("Bitte diese Seite als Screenshot schicken.", "Please send a screenshot of this page."),
            15, 400, "onSurfaceVariant", 8);
        String text = plugin.report.text();
        label(c, text.isEmpty() ? T.s("Noch nichts abgespielt", "Nothing played yet") : text, 13, 400, "onSurface", 12)
            .setTextIsSelectable(true);
    }

    private void play(PlexServer.Item item, PlexServer.Quality quality) {
        stopPlayback();
        screen++;
        removeAllViews();
        shell.setHeader(KsViewHeader.create().canGoBack(true).clearTabs());
        player = new PlayerPane(getContext(), plugin, theme, shell, item, quality);
        addView(player, new LayoutParams(-1, -1));
        player.start();
    }

    private void stopPlayback() {
        if (player == null) return;
        PlayerPane old = player;
        player = null;
        old.release();
        if (!disposed) refresh();
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        stopPlayback();
        plugin.report.listen(null);
        if (plugin.view == this) plugin.view = null;
    }
}
