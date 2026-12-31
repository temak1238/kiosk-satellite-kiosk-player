// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.KsViewContext;
import me.jxl.kiosk.plugins.KsViewHeader;
import me.jxl.kiosk.plugins.PluginViewFactory;

/** The library: home, movies, shows, search, title pages, sign-in and the lock screen. Main thread only. */
@SuppressLint("ViewConstructor")
final class BrowseView extends FrameLayout {
    static final class Factory implements PluginViewFactory {
        private final VideoPlugin plugin;

        Factory(VideoPlugin plugin) {
            this.plugin = plugin;
        }

        @Override public View create(Context context, KsTheme theme, KsViewContext shell) {
            if (plugin.view != null) plugin.view.dispose();
            plugin.view = new BrowseView(context, plugin, theme, shell);
            return plugin.view;
        }

        @Override public void onThemeChanged(View view, KsTheme theme) {
            BrowseView v = (BrowseView) view;
            v.ui = new Ui(v.getContext(), v.plugin, theme);
            v.restart();
        }

        @Override public void onLayoutChanged(View view, KsViewContext shell) {
            ((BrowseView) view).layoutChanged();
        }

        @Override public void onTabSelected(View view, String tabId) {
            ((BrowseView) view).tab(tabId);
        }

        @Override public void onAction(View view, String actionId) {
            if ("user".equals(actionId)) ((BrowseView) view).plugin.switchUser();
            else ((BrowseView) view).search();
        }

        @Override public boolean onBack(View view) {
            return ((BrowseView) view).back();
        }

        @Override public void onDestroy(View view) {
            ((BrowseView) view).dispose();
        }
    }

    private static final int PAGE = 60;

    private final VideoPlugin plugin;
    private final KsViewContext shell;
    private Ui ui;
    private String tab = "home";
    /** Pages below the one on screen. */
    private final Deque<View> below = new ArrayDeque<>();
    private Detail detail;
    private boolean disposed;
    private boolean homeOutdated;
    /** Rises with every new page, so late answers do not replace what the user opened since. */
    private int screen;

    private BrowseView(Context context, VideoPlugin plugin, KsTheme theme, KsViewContext shell) {
        super(context);
        this.plugin = plugin;
        this.shell = shell;
        ui = new Ui(context, plugin, theme);
        restart();
    }

    void dispose() {
        disposed = true;
        screen++;
        if (plugin.view == this) plugin.view = null;
    }

    void close() {
        shell.close();
    }

    /** Starts over, for example after signing in or when the lock changed. */
    void restart() {
        tab(tab);
    }

    /** A title was played, so its progress changed. */
    void played(Item item) {
        homeOutdated = true;
        Detail shown = detail;
        if (shown == null) return;
        // Behind the last progress report, so Plex already knows it. A finished episode makes room for the next one.
        plugin.inOrder(() -> plugin.ui(() -> {
            // Other shows can only be played from their own page, so this is always the page of the last episode.
            if (detail == shown) shown.reload(item.episode() && item.resumeMs > 0 ? item.key : null);
        }));
    }

    // Navigation

    private void tab(String id) {
        boolean youtube = plugin.youtubeShown();
        tab = "movies".equals(id) || "shows".equals(id) || youtube && "youtube".equals(id) ? id : "home";
        below.clear();
        detail = null;
        setBackgroundColor(ui.theme.groundColor());
        header(null, false);
        Viewer v = plugin.viewer;
        if (!plugin.allowed(v)) locked();
        else if (!plugin.signedIn() && "youtube".equals(tab)) youtube();
        else if (!plugin.signedIn()) welcome();
        else if (v.kind == Viewer.Kind.UNKNOWN) show(waiting());
        else if (v.kind == Viewer.Kind.NOBODY) nobody();
        else if (v.kind == Viewer.Kind.USER && v.token == null) unlock(null, null);
        else if (plugin.requested()) voice(plugin.takeRequest());
        else if ("home".equals(tab)) home();
        else if ("youtube".equals(tab)) youtube();
        else grid("movies".equals(tab) ? "movie" : "show", null);
    }

    private void header(String trail, boolean canGoBack) {
        String path = trail;
        // Upright screens only show the icon of the user button, so the name goes beside the title there.
        if (path == null && KsViewContext.LAYOUT_NARROW.equals(shell.layoutClass())) path = libraryOwner();
        KsViewHeader h = KsViewHeader.create().trail(clip(path)).canGoBack(canGoBack);
        if (canGoBack || !ready()) {
            h.clearTabs().clearActions();
            if (!canGoBack && plugin.signedIn()) userButton(h);
            if (!canGoBack && !plugin.signedIn() && plugin.allowed(plugin.viewer) && plugin.youtubeShown()) {
                // YouTube works without a Plex account.
                h.addTab("home", "Plex", "mdi:plex").addTab("youtube", "YouTube", "mdi:youtube").activeTab(tab);
                if ("youtube".equals(tab) && plugin.googleSignedIn()) searchButton(h);
            }
        } else {
            h.addTab("home", T.s("Start", "Home"), "mdi:home-outline").addTab("movies", T.s("Filme", "Movies"), "mdi:movie-outline")
                .addTab("shows", T.s("Serien", "Shows"), "mdi:television-classic");
            if (plugin.youtubeShown()) h.addTab("youtube", "YouTube", "mdi:youtube");
            h.activeTab(tab);
            if (!"youtube".equals(tab) || plugin.googleSignedIn()) searchButton(h);
            else h.clearActions();
            userButton(h);
        }
        shell.setHeader(h);
    }

    private static void searchButton(KsViewHeader h) {
        h.addAction("search", T.s("Suche", "Search"), "mdi:magnify", false);
    }

    /** Shows whose library this is. Left out while everyone shares the signed-in account. */
    private void userButton(KsViewHeader h) {
        String name = libraryOwner();
        if (name == null) return;
        // Kiosk Satellite refuses labels that are empty or over 32 characters.
        if (name.length() > 24) name = name.substring(0, 23).trim() + "…";
        h.addAction("user", name.isEmpty() ? T.s("Benutzer", "User") : name, "mdi:account-circle", false);
    }

    /** The Plex user on screen, or the kiosk user while there is none. Null when everyone shares one account. */
    private String libraryOwner() {
        Viewer v = plugin.viewer;
        if (v.kind == Viewer.Kind.ACCOUNT || v.kind == Viewer.Kind.UNKNOWN) return null;
        return v.name != null ? v.name : plugin.userName;
    }

    /** The kiosk was turned or its UI scale changed. */
    private void layoutChanged() {
        if (below.isEmpty()) header(null, false);
        if (detail != null && detail.data != null) detail.render();
    }

    void nameChanged() {
        if (below.isEmpty()) header(null, false);
    }

    /** Kiosk Satellite refuses a header text over 40 characters and would stop the plugin. */
    static String clip(String text) {
        String t = text == null ? "" : text.trim();
        return t.length() <= 40 ? t : t.substring(0, 39).trim() + "…";
    }

    private void show(View page) {
        screen++;
        removeAllViews();
        addView(page, new LayoutParams(-1, -1));
    }

    private void push(View page, String trail) {
        if (getChildCount() > 0) below.push(getChildAt(0));
        show(page);
        header(trail, true);
    }

    private boolean back() {
        if (Ui.closeSheet(this)) return true;
        hideKeyboard();
        if (below.isEmpty()) return false;
        detail = null;
        View page = below.pop();
        show(page);
        if (below.isEmpty()) {
            header(null, false);
            if (homeOutdated && "home".equals(tab)) home();
        } else {
            header(T.s("Suche", "Search"), true);
        }
        return true;
    }

    private LinearLayout column(ScrollView in) {
        LinearLayout c = ui.box(true);
        c.setPadding(ui.px(20), ui.px(8), ui.px(20), ui.px(32));
        in.addView(c, new ViewGroup.LayoutParams(-1, -2));
        return c;
    }

    private View waiting() {
        FrameLayout f = new FrameLayout(getContext());
        f.addView(new ProgressBar(getContext()), new LayoutParams(ui.px(56), ui.px(56), Gravity.CENTER));
        return f;
    }

    private View note(String icon, String title, String text, String button, Runnable action) {
        LinearLayout c = ui.box(true);
        c.setGravity(Gravity.CENTER);
        c.setPadding(ui.px(32), 0, ui.px(32), 0);
        ImageView i = new ImageView(getContext());
        i.setImageDrawable(ui.theme.icon(icon, "primary"));
        c.addView(i, new LinearLayout.LayoutParams(ui.px(64), ui.px(64)));
        TextView t = ui.text(title, 24, 600, "onSurface");
        t.setGravity(Gravity.CENTER);
        c.addView(t, Ui.at(-1, -2, 0, ui.px(16)));
        TextView d = ui.text(text, 16, 400, "onSurfaceVariant");
        d.setGravity(Gravity.CENTER);
        c.addView(d, Ui.at(-1, -2, 0, ui.px(8)));
        if (button != null) c.addView(ui.button(button, true, action), Ui.at(-2, -2, 0, ui.px(20)));
        return c;
    }

    private View failure(String error, Runnable retry) {
        return note("mdi:cloud-alert-outline", T.s("Das hat nicht geklappt", "That did not work"), error,
            T.s("Nochmal versuchen", "Try again"), retry);
    }

    private void locked() {
        show(note("mdi:lock-outline", T.s("Videos sind gerade gesperrt", "Videos are locked right now"),
            T.s("Freigeben geht nur über Home Assistant.",
                "They can only be unlocked in Home Assistant."), null, null));
    }

    /** Whether the library of the active person can be shown. */
    private boolean ready() {
        Viewer v = plugin.viewer;
        return plugin.allowed(v) && plugin.signedIn()
            && (v.kind == Viewer.Kind.ACCOUNT || v.kind == Viewer.Kind.USER && v.token != null);
    }

    /** Another person took over the kiosk, so nothing of the last one stays on screen. */
    void userChanged() {
        hideKeyboard();
        tab("home");
    }

    private void nobody() {
        show(note("mdi:account-question-outline", T.s("Für dich ist kein Plex-Benutzer eingerichtet",
            "No Plex user is set up for you"), T.s("Wechsle oben rechts den Benutzer oder ordne ihn in den Einstellungen des Plugins zu.",
            "Switch the user at the top right, or assign this one in the settings of the plugin."), null, null));
    }

    /** Signs in as the Plex user of the active person and asks for the PIN when there is one. */
    private void unlock(String pin, TextView problem) {
        if (problem == null) show(waiting());
        int at = screen;
        plugin.unlockUser(pin, (ok, error) -> {
            if (at != screen) return;
            if (error == null) tab(tab);
            else if (problem != null) problem.setText(error);
            else show(failure(error, this::restart));
        }, () -> {
            if (at == screen) askPin();
        });
    }

    private void askPin() {
        ScrollView scroll = new ScrollView(getContext());
        scroll.setFillViewport(true);
        LinearLayout c = ui.box(true);
        c.setGravity(Gravity.CENTER);
        scroll.addView(c, new ViewGroup.LayoutParams(-1, -1));
        TextView title = ui.text(T.s("Plex-PIN eingeben", "Enter the Plex PIN"), 22, 600, "onSurface");
        title.setGravity(Gravity.CENTER);
        c.addView(title);
        TextView dots = ui.text("○ ○ ○ ○", 30, 600, "primary");
        dots.setGravity(Gravity.CENTER);
        c.addView(dots, Ui.at(-1, -2, 0, ui.px(8)));
        TextView problem = ui.text("", 15, 400, "error");
        problem.setGravity(Gravity.CENTER);
        c.addView(problem, Ui.at(-1, -2, 0, ui.px(4)));
        StringBuilder typed = new StringBuilder();
        String[][] keys = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {"", "0", "⌫"}};
        for (String[] line : keys) {
            LinearLayout row = ui.box(false);
            for (String key : line) {
                TextView b = ui.button(key, false, () -> {
                    if (key.isEmpty() || typed.length() >= 4 && !"⌫".equals(key)) return;
                    if (!"⌫".equals(key)) typed.append(key);
                    else if (typed.length() > 0) typed.setLength(typed.length() - 1);
                    StringBuilder shown = new StringBuilder();
                    for (int i = 0; i < 4; i++) shown.append(i > 0 ? " " : "").append(i < typed.length() ? "●" : "○");
                    dots.setText(shown);
                    if (typed.length() < 4) return;
                    // A wrong PIN leaves the pad open for another try.
                    problem.setText("");
                    String pin = typed.toString();
                    typed.setLength(0);
                    unlock(pin, problem);
                    plugin.later(() -> {
                        if (typed.length() == 0) dots.setText("○ ○ ○ ○");
                    }, 400);
                });
                b.setTextSize(22);
                if (key.isEmpty()) b.setVisibility(INVISIBLE);
                LinearLayout.LayoutParams lp = Ui.at(ui.px(96), ui.px(56), ui.px(6), ui.px(12));
                lp.rightMargin = ui.px(6);
                row.addView(b, lp);
            }
            c.addView(row, new LinearLayout.LayoutParams(-2, -2));
        }
        show(scroll);
    }

    // Sign-in

    private void welcome() {
        show(note("mdi:movie-open-play-outline", T.s("Mit Plex anmelden", "Sign in with Plex"),
            T.s("Den Code gibst du am Handy oder PC ein. Dein Plex-Passwort sieht der Kiosk nie.",
                "You enter the code on your phone or computer. The kiosk never sees your Plex password."),
            T.s("Anmelden", "Sign in"), this::signIn));
    }

    private void signIn() {
        show(waiting());
        int at = screen;
        String wanted = plugin.text("serverUrl");
        plugin.background(() -> {
            try {
                PlexAccount.Choice choice = plugin.signIn(wanted, code -> plugin.ui(() -> {
                    if (at != screen) return;
                    LinearLayout c = (LinearLayout) note("mdi:cellphone-link", code,
                        T.s("Öffne am Handy oder PC plex.tv/link und gib diesen Code ein.",
                            "Open plex.tv/link on your phone or computer and enter this code."), null, null);
                    ((TextView) c.getChildAt(1)).setTextSize(56);
                    removeAllViews();
                    addView(c, new LayoutParams(-1, -1));
                }), (code, left) -> true, () -> at == screen);
                if (choice == null) return;
                plugin.signedIn(choice);
                plugin.ui(() -> {
                    if (at == screen) restart();
                });
            } catch (IOException e) {
                plugin.log("Sign-in failed: " + e.getMessage());
                plugin.ui(() -> {
                    if (at == screen) show(failure(String.valueOf(e.getMessage()), this::signIn));
                });
            }
        });
    }

    // Home

    private void home() {
        homeOutdated = false;
        show(waiting());
        int at = screen;
        plugin.fetch(PlexServer::home, (shelves, error) -> {
            if (at != screen) return;
            if (error != null) {
                show(failure(error, this::home));
                return;
            }
            if (shelves.isEmpty()) {
                show(note("mdi:movie-off-outline", T.s("Noch nichts da", "Nothing here yet"),
                    T.s("Auf dem Server gibt es keine Filme oder Serien.", "The server has no movies or shows."), null, null));
                return;
            }
            ScrollView scroll = new ScrollView(getContext());
            LinearLayout c = column(scroll);
            for (PlexServer.Shelf shelf : shelves) {
                c.addView(ui.text(shelf.title, 20, 600, "onSurface"), Ui.at(-1, -2, 0, ui.px(16)));
                HorizontalScrollView row = new HorizontalScrollView(getContext());
                row.setHorizontalScrollBarEnabled(false);
                LinearLayout tiles = ui.box(false);
                for (Item item : shelf.items) {
                    Tile t = new Tile(shelf.resume);
                    t.show(item);
                    plugin.onClick(t, () -> open(item));
                    tiles.addView(t, Ui.at(ui.px(shelf.resume ? 240 : 132), -2, tiles.getChildCount() == 0 ? 0 : ui.px(14), 0));
                }
                row.addView(tiles);
                c.addView(row, Ui.at(-1, -2, 0, ui.px(10)));
            }
            show(scroll);
        });
    }

    // YouTube

    private void youtube() {
        show(waiting());
        int at = screen;
        if (!plugin.googleSignedIn()) {
            plugin.youtube((rows, error) -> {
                if (at == screen) youtube(rows, null, null);
            });
            return;
        }
        plugin.googleAccount((account, problem) -> {
            if (at != screen) return;
            plugin.youtube((rows, error) -> {
                if (at == screen) youtube(rows, account, problem);
            });
        });
    }

    private void youtube(List<YouTube.Shelf> rows, VideoPlugin.Account account, String problem) {
        ScrollView scroll = new ScrollView(getContext());
        LinearLayout c = column(scroll);
        if (problem != null) c.addView(ui.text(problem, 15, 400, "error"), Ui.at(-1, -2, 0, ui.px(12)));
        if (plugin.googleOffered() && !plugin.googleSignedIn()) {
            c.addView(ui.button(T.s("Mit Google anmelden", "Sign in with Google"), true, this::googleSignIn),
                Ui.at(-2, -2, 0, ui.px(12)));
            c.addView(ui.text(T.s("Zeigt deine Abos und Wiedergabelisten und schaltet die Suche ein.",
                "Shows your subscriptions and playlists and turns on the search."), 14, 400, "onSurfaceVariant"), Ui.at(-1, -2, 0, ui.px(6)));
        }
        if (account != null) {
            videoRow(c, T.s("Neu aus deinen Abos", "New from your subscriptions"), account.fresh);
        }
        for (YouTube.Shelf shelf : rows) {
            if (shelf.problem == null) {
                videoRow(c, shelf.title, shelf.videos);
                continue;
            }
            c.addView(ui.text(shelf.title, 20, 600, "onSurface"), Ui.at(-1, -2, 0, ui.px(16)));
            c.addView(ui.text(shelf.problem, 15, 400, "onSurfaceVariant"), Ui.at(-1, -2, 0, ui.px(8)));
        }
        if (account != null) {
            collectionRow(c, T.s("Deine Wiedergabelisten", "Your playlists"), account.playlists, false);
            collectionRow(c, T.s("Deine Kanäle", "Your channels"), account.channels, true);
        }
        if (plugin.googleSignedIn()) {
            LinearLayout foot = ui.box(false);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            foot.addView(ui.text(T.s("YouTube-Konto: ", "YouTube account: ") + plugin.googleName(), 14, 400, "onSurfaceVariant"));
            foot.addView(ui.button(T.s("Abmelden", "Sign out"), false, () -> ui.sheet(this,
                T.s("Von Google abmelden?", "Sign out of Google?"), Arrays.asList(T.s("Abmelden", "Sign out"),
                    T.s("Angemeldet bleiben", "Stay signed in")), 1, i -> plugin.googleSignOut((ok, error) -> restart()))),
                Ui.at(-2, -2, ui.px(12), 0));
            c.addView(foot, Ui.at(-1, -2, 0, ui.px(28)));
        }
        show(scroll);
    }

    private LinearLayout row(LinearLayout to, String title) {
        to.addView(ui.text(title, 20, 600, "onSurface"), Ui.at(-1, -2, 0, ui.px(16)));
        HorizontalScrollView scroll = new HorizontalScrollView(getContext());
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tiles = ui.box(false);
        scroll.addView(tiles);
        to.addView(scroll, Ui.at(-1, -2, 0, ui.px(10)));
        return tiles;
    }

    private void videoRow(LinearLayout to, String title, List<YouTube.Video> videos) {
        if (videos.isEmpty()) return;
        LinearLayout tiles = row(to, title);
        for (YouTube.Video video : videos) {
            Tile t = new Tile(true);
            t.show(video);
            plugin.onClick(t, () -> plugin.play(video));
            tiles.addView(t, Ui.at(ui.px(240), -2, tiles.getChildCount() == 0 ? 0 : ui.px(14), 0));
        }
    }

    private void collectionRow(LinearLayout to, String title, List<Google.Collection> all, boolean channels) {
        if (all.isEmpty()) return;
        LinearLayout tiles = row(to, title);
        for (Google.Collection one : all) {
            Tile t = new Tile(true);
            t.show(one);
            plugin.onClick(t, () -> {
                VideoGrid grid = new VideoGrid();
                push(grid.page, one.title);
                VideoPlugin.Done<List<YouTube.Video>> done = grid::set;
                if (channels) plugin.youtubeChannel(one.id, done);
                else plugin.googlePlaylist(one.id, done);
            });
            tiles.addView(t, Ui.at(ui.px(180), -2, tiles.getChildCount() == 0 ? 0 : ui.px(14), 0));
        }
    }

    /** Videos below each other, for one channel, one playlist or a search. */
    private final class VideoGrid extends BaseAdapter {
        final LinearLayout page = ui.box(true);
        final TextView info = ui.text(T.s("Lädt …", "Loading …"), 15, 400, "onSurfaceVariant");
        private List<YouTube.Video> videos = Collections.emptyList();

        VideoGrid() {
            info.setPadding(ui.px(22), ui.px(8), ui.px(20), 0);
            page.addView(info);
            GridView grid = new GridView(getContext());
            grid.setNumColumns(GridView.AUTO_FIT);
            grid.setColumnWidth(ui.px(220));
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            grid.setHorizontalSpacing(ui.px(14));
            grid.setVerticalSpacing(ui.px(16));
            grid.setPadding(ui.px(20), ui.px(8), ui.px(20), ui.px(24));
            grid.setClipToPadding(false);
            grid.setSelector(android.R.color.transparent);
            grid.setAdapter(this);
            grid.setOnItemClickListener((p, v, at, id) -> plugin.guard(() -> plugin.play(videos.get(at))));
            page.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        }

        void set(List<YouTube.Video> all, String error) {
            videos = all == null ? Collections.emptyList() : all;
            info.setText(error != null ? error : videos.isEmpty() ? T.s("Keine Videos", "No videos") : "");
            info.setVisibility(info.length() == 0 ? GONE : VISIBLE);
            notifyDataSetChanged();
        }

        @Override public int getCount() { return videos.size(); }
        @Override public Object getItem(int at) { return videos.get(at); }
        @Override public long getItemId(int at) { return at; }

        @Override public View getView(int at, View old, ViewGroup parent) {
            Tile t = old instanceof Tile ? (Tile) old : new Tile(true);
            t.show(videos.get(at));
            return t;
        }
    }

    private void googleSignIn() {
        show(waiting());
        int at = screen;
        plugin.googleSignIn(code -> plugin.ui(() -> {
            if (at != screen) return;
            LinearLayout c = (LinearLayout) note("mdi:cellphone-link", code,
                T.s("Öffne am Handy oder PC google.com/device und gib diesen Code ein.",
                    "Open google.com/device on your phone or computer and enter this code."), T.s("Abbrechen", "Cancel"), this::restart);
            ((TextView) c.getChildAt(1)).setTextSize(48);
            removeAllViews();
            addView(c, new LayoutParams(-1, -1));
        }), () -> at == screen, (ok, error) -> {
            if (at != screen) return;
            if (error != null) show(failure(error, this::googleSignIn));
            else restart();
        });
    }

    /** Google allows 100 searches a day, so this one waits for the search key. */
    private void youtubeSearch() {
        if (!plugin.googleSignedIn() || !below.isEmpty()) return;
        VideoGrid grid = new VideoGrid();
        grid.info.setText("");
        EditText field = searchField(T.s("YouTube durchsuchen", "Search YouTube"));
        LinearLayout.LayoutParams lp = Ui.at(-1, -2, ui.px(20), ui.px(8));
        lp.rightMargin = ui.px(20);
        grid.page.addView(field, 0, lp);
        push(grid.page, T.s("Suche", "Search"));
        int[] round = {0};
        field.setOnEditorActionListener((v, action, key) -> {
            plugin.guard(() -> {
                String text = field.getText().toString().trim();
                // Hardware keyboards report the key twice, going down and up.
                if (text.isEmpty() || key != null && key.getAction() != KeyEvent.ACTION_DOWN) return;
                hideKeyboard();
                int mine = ++round[0];
                grid.info.setText(T.s("Sucht …", "Searching …"));
                grid.info.setVisibility(VISIBLE);
                plugin.googleSearch(text, (found, error) -> {
                    if (mine == round[0] && !disposed) grid.set(found, error);
                });
            });
            return true;
        });
        focus(field);
    }

    /** A picture with a title, upright for libraries and wide with progress for "Continue watching". */
    private final class Tile extends LinearLayout {
        private final boolean wide;
        private final ImageView picture = ui.picture();
        private final TextView title = ui.line("", 14, 500, "onSurface");
        private final TextView detail = ui.line("", 12.5f, 400, "onSurfaceVariant");
        private final View done = new View(BrowseView.this.getContext());
        private final LinearLayout bar = ui.box(false);

        Tile(boolean wide) {
            super(BrowseView.this.getContext());
            this.wide = wide;
            setOrientation(VERTICAL);
            addView(picture, new LayoutParams(-1, 0));
            if (wide) {
                bar.setBackgroundColor(ui.theme.color("surfaceContainerHighest"));
                done.setBackgroundColor(ui.theme.color("primary"));
                bar.addView(done, new LayoutParams(0, -1, 0));
                bar.addView(new View(getContext()), new LayoutParams(0, -1, 1));
                addView(bar, Ui.at(-1, ui.px(4), 0, ui.px(6)));
            }
            addView(title, Ui.at(-1, -2, 0, ui.px(6)));
            addView(detail, new LayoutParams(-1, -2));
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            picture.getLayoutParams().height = wide ? w * 9 / 16 : w * 3 / 2;
            super.onMeasure(widthSpec, heightSpec);
        }

        void show(YouTube.Video video) {
            title.setText(video.title);
            title.setSingleLine(false);
            title.setMaxLines(2);
            detail.setText(video.channel + (video.day().isEmpty() ? "" : " · " + video.day()));
            bar.setVisibility(GONE);
            plugin.images.load(picture, video.picture(), 320, 180);
        }

        void show(Google.Collection one) {
            title.setText(one.title);
            detail.setVisibility(GONE);
            bar.setVisibility(GONE);
            plugin.images.load(picture, one.picture, 320, 180);
        }

        void show(Item item) {
            title.setText(item.episode() ? item.showTitle : item.title);
            String path = wide ? (item.episode() || item.art.isEmpty() ? item.thumb : item.art) : item.poster;
            plugin.images.load(picture, path, ui.px(wide ? 240 : 150), ui.px(wide ? 135 : 225));
            if (!wide) {
                detail.setText(item.year > 0 ? String.valueOf(item.year) : " ");
                return;
            }
            float part = item.durationMs > 0 ? Math.min(1f, (float) item.resumeMs / item.durationMs) : 0;
            ((LayoutParams) done.getLayoutParams()).weight = part;
            ((LayoutParams) bar.getChildAt(1).getLayoutParams()).weight = 1 - part;
            bar.setVisibility(part > 0 ? VISIBLE : INVISIBLE);
            String left = item.resumeMs > 0 ? T.s("noch ", "") + Ui.minutes(item.durationMs - item.resumeMs) + T.s("", " left")
                : Ui.minutes(item.durationMs);
            detail.setText(item.episode() ? item.shortNumber() + " · " + left : left);
        }
    }

    // Movies and shows

    private void grid(String type, PlexServer.Section wanted) {
        show(waiting());
        int at = screen;
        plugin.fetch(PlexServer::sections, (all, error) -> {
            if (at != screen) return;
            if (error != null) {
                show(failure(error, () -> grid(type, wanted)));
                return;
            }
            List<PlexServer.Section> mine = new ArrayList<>();
            for (PlexServer.Section s : all) if (s.type.equals(type)) mine.add(s);
            if (mine.isEmpty()) {
                show(note("mdi:movie-off-outline", T.s("Keine Mediathek", "No library"),
                    T.s("Auf dem Server gibt es dafür keine Mediathek.", "The server has no library for this."), null, null));
                return;
            }
            PlexServer.Section current = mine.get(0);
            for (PlexServer.Section s : mine) if (wanted != null && s.key.equals(wanted.key)) current = s;
            LinearLayout page = ui.box(true);
            if (mine.size() > 1) {
                HorizontalScrollView scroll = new HorizontalScrollView(getContext());
                scroll.setHorizontalScrollBarEnabled(false);
                LinearLayout chips = ui.box(false);
                chips.setPadding(ui.px(20), ui.px(4), ui.px(20), ui.px(4));
                for (PlexServer.Section s : mine) {
                    chips.addView(ui.button(s.title, s == current, () -> grid(type, s)),
                        Ui.at(-2, -2, chips.getChildCount() == 0 ? 0 : ui.px(8), 0));
                }
                scroll.addView(chips);
                page.addView(scroll);
            }
            PlexServer.Section section = current;
            Tiles tiles = new Tiles((from, done) -> plugin.fetch(s -> s.page(section, "titleSort", from, PAGE), done));
            page.addView(tiles.grid, new LinearLayout.LayoutParams(-1, 0, 1));
            show(page);
            tiles.more();
        });
    }

    private interface Source {
        void load(int from, VideoPlugin.Done<PlexServer.Page> done);
    }

    /** A grid of posters that loads the next page when the end comes near. */
    private final class Tiles extends BaseAdapter {
        final GridView grid = new GridView(getContext());
        private final List<Item> items = new ArrayList<>();
        private final Source source;
        private int total = 1;
        private int asked;
        private boolean loading;

        Tiles(Source source) {
            this.source = source;
            grid.setNumColumns(GridView.AUTO_FIT);
            grid.setColumnWidth(ui.px(132));
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            grid.setHorizontalSpacing(ui.px(14));
            grid.setVerticalSpacing(ui.px(16));
            grid.setPadding(ui.px(20), ui.px(8), ui.px(20), ui.px(24));
            grid.setClipToPadding(false);
            grid.setSelector(android.R.color.transparent);
            grid.setAdapter(this);
            grid.setOnItemClickListener((p, v, at, id) -> plugin.guard(() -> open(items.get(at))));
            grid.setOnScrollListener(new AbsListView.OnScrollListener() {
                @Override public void onScrollStateChanged(AbsListView v, int state) {}

                @Override public void onScroll(AbsListView v, int first, int visible, int count) {
                    if (count > 0 && first + visible > count - 18) plugin.guard(Tiles.this::more);
                }
            });
        }

        void set(List<Item> all) {
            items.clear();
            items.addAll(all);
            notifyDataSetChanged();
        }

        void more() {
            if (loading || source == null || asked >= total) return;
            loading = true;
            source.load(asked, (page, error) -> {
                loading = false;
                if (disposed) return;
                if (error != null) {
                    if (items.isEmpty()) show(failure(error, BrowseView.this::restart));
                    return;
                }
                asked += PAGE;
                total = page.total;
                items.addAll(page.items);
                notifyDataSetChanged();
            });
        }

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int at) { return items.get(at); }
        @Override public long getItemId(int at) { return at; }

        @Override public View getView(int at, View old, ViewGroup parent) {
            Tile t = old instanceof Tile ? (Tile) old : new Tile(false);
            t.show(items.get(at));
            return t;
        }
    }

    // Search

    /** Plays what was asked for by voice, or shows what it could have been. */
    private void voice(Voice.Request wanted) {
        hideKeyboard();
        tab = "home";
        header(null, false);
        show(waiting());
        int at = screen;
        plugin.fetch(s -> s.find(wanted), (found, error) -> {
            if (disposed || at != screen) return;
            if (error != null) {
                show(failure(error, () -> voice(wanted)));
                return;
            }
            plugin.log("Voice: " + (found.play != null ? "playing" : found.choices.size() + " titles"));
            // The page behind the player.
            tab("home");
            if (found.play != null) {
                plugin.play(getContext(), found.play, found.play.resumeMs);
                return;
            }
            // The choice would stay hidden behind a running video. Nothing found is no reason to end one.
            if (!found.choices.isEmpty()) plugin.stopPlayback();
            search(wanted.title, found.choices);
        });
    }

    private void search() {
        search(null, null);
    }

    /** @param given what was searched for already, with its results, or null for an empty search */
    private void search(String given, List<Item> results) {
        if ("youtube".equals(tab)) {
            youtubeSearch();
            return;
        }
        if (!ready() || !below.isEmpty()) return;
        LinearLayout page = ui.box(true);
        EditText field = searchField(T.s("Film oder Serie", "Movie or show"));
        LinearLayout.LayoutParams lp = Ui.at(-1, -2, ui.px(20), ui.px(8));
        lp.rightMargin = ui.px(20);
        page.addView(field, lp);
        TextView info = ui.text("", 15, 400, "onSurfaceVariant");
        info.setPadding(ui.px(22), ui.px(8), ui.px(20), 0);
        page.addView(info);
        Tiles tiles = new Tiles(null);
        page.addView(tiles.grid, new LinearLayout.LayoutParams(-1, 0, 1));
        push(page, T.s("Suche", "Search"));
        if (given != null) {
            field.setText(given);
            tiles.set(results);
            if (results.isEmpty()) info.setText(T.s("Nichts gefunden", "Nothing found"));
        }
        int[] round = {0};
        Runnable run = () -> {
            String text = field.getText().toString().trim();
            int mine = ++round[0];
            if (text.length() < 2) {
                tiles.set(Collections.emptyList());
                info.setText("");
                return;
            }
            plugin.fetch(s -> s.search(text), (found, error) -> {
                if (mine != round[0] || disposed) return;
                tiles.set(error == null ? found : Collections.emptyList());
                info.setText(error != null ? error : found.isEmpty() ? T.s("Nichts gefunden", "Nothing found") : "");
            });
        };
        field.addTextChangedListener(new TextWatcher() {
            private int typed;

            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) {
                int id = ++typed;
                plugin.later(() -> {
                    if (id == typed) run.run();
                }, 400);
            }
        });
        field.setOnEditorActionListener((v, action, key) -> {
            plugin.guard(() -> {
                run.run();
                hideKeyboard();
            });
            return true;
        });
        if (given == null) focus(field);
    }

    private EditText searchField(String hint) {
        EditText field = new EditText(getContext());
        field.setHint(hint);
        ui.theme.styleText(field, 18, 400, "onSurface");
        field.setHintTextColor(ui.theme.color("onSurfaceVariant"));
        field.setBackground(ui.theme.panel());
        field.setPadding(ui.px(18), ui.px(12), ui.px(18), ui.px(12));
        field.setSingleLine(true);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        return field;
    }

    private void focus(EditText field) {
        field.requestFocus();
        plugin.later(() -> {
            InputMethodManager m = keyboard();
            if (m != null && field.isAttachedToWindow()) m.showSoftInput(field, 0);
        }, 250);
    }

    private InputMethodManager keyboard() {
        return (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
    }

    private void hideKeyboard() {
        InputMethodManager m = keyboard();
        if (m != null && getWindowToken() != null) m.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    // Title page

    private void open(Item item) {
        hideKeyboard();
        Detail d = new Detail(item);
        push(d.root, item.episode() ? item.showTitle : item.title);
        detail = d;
        d.reload(item.episode() ? item.key : null);
    }

    /** What the background thread collects for a title page. */
    private static final class Data {
        Item show;
        Item current;
        List<Item> seasons = Collections.emptyList();
        String seasonKey;
        List<Item> episodes = Collections.emptyList();
    }

    /** A movie, or a show with its seasons and one chosen episode. */
    private final class Detail {
        final FrameLayout root = new FrameLayout(getContext());
        private final String showKey;
        private final String movieKey;
        private Data data;
        Item current;
        private int round;

        Detail(Item item) {
            showKey = item.episode() ? item.showKey : "show".equals(item.type) ? item.key : null;
            movieKey = showKey == null ? item.key : null;
            root.addView(waiting(), new LayoutParams(-1, -1));
        }

        /** @param episodeKey the episode to show, or null for the one Plex would go on with */
        void reload(String episodeKey) {
            int mine = ++round;
            plugin.fetch(s -> collect(s, episodeKey), (d, error) -> {
                if (disposed || mine != round) return;
                if (error != null) {
                    root.removeAllViews();
                    root.addView(failure(error, () -> reload(episodeKey)), new LayoutParams(-1, -1));
                    return;
                }
                data = d;
                current = d.current;
                render();
            });
        }

        private Data collect(PlexServer s, String episodeKey) throws IOException {
            Data d = new Data();
            if (movieKey != null) {
                d.current = s.details(movieKey);
                return d;
            }
            d.show = s.details(showKey);
            d.seasons = s.children(showKey);
            String key = episodeKey != null ? episodeKey : s.nextEpisode(showKey);
            if (key != null) {
                d.current = s.details(key);
                d.seasonKey = d.current.seasonKey;
            } else if (!d.seasons.isEmpty()) {
                // Specials come first in Plex, but nobody starts a show with them.
                Item first = d.seasons.get(0);
                if (first.index == 0 && d.seasons.size() > 1) first = d.seasons.get(1);
                d.seasonKey = first.key;
            }
            if (d.seasonKey != null) d.episodes = s.children(d.seasonKey);
            if (d.current == null && !d.episodes.isEmpty()) d.current = s.details(d.episodes.get(0).key);
            return d;
        }

        private void season(Item season) {
            int mine = ++round;
            plugin.fetch(s -> s.children(season.key), (episodes, error) -> {
                if (disposed || mine != round || error != null) return;
                data.seasonKey = season.key;
                data.episodes = episodes;
                render();
            });
        }

        private void render() {
            Item head = data.show != null ? data.show : current;
            ScrollView old = root.getChildCount() > 1 && root.getChildAt(1) instanceof ScrollView
                ? (ScrollView) root.getChildAt(1) : null;
            int scrolled = old == null ? 0 : old.getScrollY();
            root.removeAllViews();
            ImageView back = new ImageView(getContext());
            back.setScaleType(ImageView.ScaleType.CENTER_CROP);
            FrameLayout dim = new FrameLayout(getContext());
            dim.addView(back, new LayoutParams(-1, -1));
            dim.setAlpha(0.22f);
            root.addView(dim, new LayoutParams(-1, -1));
            plugin.images.load(back, head.art, 960, 540);

            ScrollView scroll = new ScrollView(getContext());
            LinearLayout c = column(scroll);
            // A phone has no room beside the text, an upright tablet has.
            boolean narrow = KsViewContext.LAYOUT_NARROW.equals(shell.layoutClass())
                && BrowseView.this.getWidth() > 0 && BrowseView.this.getWidth() < ui.px(480);
            boolean small = !KsViewContext.LAYOUT_ROOMY.equals(shell.layoutClass());
            LinearLayout top = ui.box(false);
            if (!narrow) {
                int w = small ? 110 : 190;
                ImageView poster = ui.picture();
                top.addView(poster, new LinearLayout.LayoutParams(ui.px(w), ui.px(w * 3 / 2)));
                plugin.images.load(poster, head.poster, ui.px(w), ui.px(w * 3 / 2));
            }
            LinearLayout info = ui.box(true);
            info.addView(ui.text(head.title, small ? 22 : 28, 600, "onSurface"));
            info.addView(ui.text(facts(head), 15, 400, "onSurfaceVariant"), Ui.at(-1, -2, 0, ui.px(4)));
            Item text = current != null && current.episode() ? current : head;
            if (text != head) {
                info.addView(ui.text(current.shortNumber() + " · " + current.title, 18, 600, "onSurface"),
                    Ui.at(-1, -2, 0, ui.px(12)));
            }
            String story = text.summary.isEmpty() ? head.summary : text.summary;
            if (!story.isEmpty()) {
                TextView s = ui.text(story, 15.5f, 400, "onSurface");
                s.setMaxLines(4);
                s.setEllipsize(TextUtils.TruncateAt.END);
                plugin.onClick(s, () -> s.setMaxLines(s.getMaxLines() == 4 ? 100 : 4));
                info.addView(s, Ui.at(-1, -2, 0, ui.px(10)));
            }
            if (current != null && current.playable()) buttons(info);
            top.addView(info, Ui.at(-1, -2, narrow ? 0 : ui.px(24), 0));
            c.addView(top);
            if (data.show != null) episodes(c);
            root.addView(scroll, new LayoutParams(-1, -1));
            if (scrolled > 0) scroll.post(() -> scroll.scrollTo(0, scrolled));
        }

        private String facts(Item it) {
            List<String> f = new ArrayList<>();
            if (it.year > 0) f.add(String.valueOf(it.year));
            if (!it.rating.isEmpty()) f.add(it.rating.startsWith("de/") ? T.s("ab ", "") + it.rating.substring(3) : it.rating);
            if (data.show != null) {
                int n = data.seasons.size();
                f.add(n + (n == 1 ? T.s(" Staffel", " season") : T.s(" Staffeln", " seasons")));
            } else if (it.durationMs > 0) {
                f.add(Ui.minutes(it.durationMs));
            }
            return TextUtils.join(" · ", f);
        }

        private void buttons(LinearLayout to) {
            HorizontalScrollView scroll = new HorizontalScrollView(getContext());
            scroll.setHorizontalScrollBarEnabled(false);
            LinearLayout row = ui.box(false);
            Item it = current;
            if (it.resumeMs > 0) {
                row.addView(ui.button(T.s("Weiter ab ", "Resume at ") + Ui.time(it.resumeMs), true,
                    () -> plugin.play(getContext(), it, it.resumeMs)));
                row.addView(ui.button(T.s("Von vorn", "From the start"), false, () -> plugin.play(getContext(), it, 0)), Ui.at(-2, -2, ui.px(8), 0));
            } else {
                row.addView(ui.button(T.s("Abspielen", "Play"), true, () -> plugin.play(getContext(), it, 0)));
            }
            Item.Stream audio = it.selected(Item.AUDIO);
            if (audio != null) {
                row.addView(ui.button(T.s("Ton: ", "Audio: ") + audio.title, false, () -> tracks(Item.AUDIO)),
                    Ui.at(-2, -2, ui.px(8), 0));
            }
            boolean any = false;
            for (Item.Stream s : it.streams) any |= s.type == Item.SUBTITLE;
            if (any) {
                Item.Stream sub = it.selected(Item.SUBTITLE);
                row.addView(ui.button(T.s("Untertitel: ", "Subtitles: ") + (sub == null ? T.s("aus", "off") : sub.title), false,
                    () -> tracks(Item.SUBTITLE)), Ui.at(-2, -2, ui.px(8), 0));
            }
            scroll.addView(row);
            to.addView(scroll, Ui.at(-1, -2, 0, ui.px(16)));
        }

        private void tracks(int type) {
            Item it = current;
            List<Long> ids = new ArrayList<>();
            List<String> names = new ArrayList<>();
            int chosen = -1;
            if (type == Item.SUBTITLE) {
                ids.add(0L);
                names.add(T.s("Aus", "Off"));
                chosen = 0;
            }
            for (Item.Stream s : it.streams) {
                if (s.type != type) continue;
                if (s.selected) chosen = ids.size();
                ids.add(s.id);
                names.add(s.title);
            }
            ui.sheet(BrowseView.this, type == Item.AUDIO ? T.s("Tonspur", "Audio track") : T.s("Untertitel", "Subtitles"),
                names, chosen, i -> {
                    long id = ids.get(i);
                    it.select(type, id);
                    render();
                    plugin.fetch(s -> {
                        s.selectStream(it, type, id);
                        return true;
                    }, (ok, error) -> { });
                });
        }

        private void episodes(LinearLayout c) {
            if (data.seasons.size() > 1) {
                HorizontalScrollView scroll = new HorizontalScrollView(getContext());
                scroll.setHorizontalScrollBarEnabled(false);
                LinearLayout chips = ui.box(false);
                for (Item s : data.seasons) {
                    chips.addView(ui.button(s.seasonName(), s.key.equals(data.seasonKey), () -> season(s)),
                        Ui.at(-2, -2, chips.getChildCount() == 0 ? 0 : ui.px(8), 0));
                }
                scroll.addView(chips);
                c.addView(scroll, Ui.at(-1, -2, 0, ui.px(20)));
            }
            for (Item e : data.episodes) {
                boolean on = current != null && e.key.equals(current.key);
                LinearLayout row = ui.box(false);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(ui.theme.tappableRow(on));
                row.setPadding(ui.px(10), ui.px(8), ui.px(16), ui.px(8));
                ImageView p = ui.picture();
                row.addView(p, new LinearLayout.LayoutParams(ui.px(112), ui.px(63)));
                plugin.images.load(p, e.thumb, ui.px(112), ui.px(63));
                TextView name = ui.text(e.index + ". " + e.title, 16, on ? 600 : 500, "onSurface");
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                lp.leftMargin = ui.px(14);
                row.addView(name, lp);
                String state = e.resumeMs > 0 ? T.s("noch ", "") + Ui.minutes(e.durationMs - e.resumeMs) + T.s("", " left")
                    : e.watched ? T.s("gesehen", "watched") : Ui.minutes(e.durationMs);
                row.addView(ui.text(state, 13.5f, 400, "onSurfaceVariant"), Ui.at(-2, -2, ui.px(12), 0));
                plugin.onClick(row, () -> episode(e));
                c.addView(row, Ui.at(-1, -2, 0, ui.px(8)));
            }
        }

        private void episode(Item e) {
            int mine = ++round;
            plugin.fetch(s -> s.details(e.key), (full, error) -> {
                if (disposed || mine != round || error != null) return;
                current = full;
                View v = root.getChildAt(root.getChildCount() - 1);
                if (v instanceof ScrollView) v.scrollTo(0, 0);
                render();
            });
        }
    }
}
