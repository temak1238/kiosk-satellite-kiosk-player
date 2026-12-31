// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import me.jxl.kiosk.plugins.KsTheme;

/**
 * Plays one YouTube video in the official embedded player. YouTube's rules forbid anything on top of that player, so
 * the title and the buttons sit in a bar above it.
 */
final class YouTubePlayer implements Running {
    private static final long AWAKE_MS = 20_000;

    private final VideoPlugin plugin;
    private final YouTube.Video video;
    private final Viewer viewer;
    private FrameLayout root;
    private FrameLayout stage;
    private WebView web;
    private Ui ui;
    private TextView notice;
    private boolean alerted;
    /** Leaves YouTube's own full screen, or null while it is not used. */
    private Runnable leaveFull;
    private boolean released;
    private boolean playing;
    private int seconds;
    private long lastAwake;
    private String published = "";

    YouTubePlayer(VideoPlugin plugin, YouTube.Video video) {
        this.plugin = plugin;
        this.video = video;
        viewer = plugin.viewer;
        publish("loading");
    }

    @Override
    public Viewer viewer() {
        return viewer;
    }

    @Override
    public View createView(Context context, KsTheme theme) {
        closeWeb();
        ui = new Ui(context, plugin, theme);
        root = new FrameLayout(context);
        root.setBackgroundColor(Color.BLACK);
        root.setKeepScreenOn(true);
        LinearLayout column = ui.box(true);
        LinearLayout bar = ui.box(false);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.px(20), 0, ui.px(8), 0);
        TextView title = ui.line(video.title, 16, 500, "onSurface");
        title.setTextColor(Color.WHITE);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        notice = ui.line("", 16, 600, "onSurface");
        notice.setTextColor(Color.WHITE);
        notice.setVisibility(View.GONE);
        bar.addView(notice, Ui.at(-2, -2, ui.px(16), 0));
        bar.addView(ui.icon("mdi:arrow-left", T.s("Zurück", "Back"), 52, Color.WHITE, plugin::stopPlayback),
            Ui.at(ui.px(52), ui.px(52), ui.px(12), 0));
        bar.addView(ui.icon("mdi:close", T.s("Schließen", "Close"), 52, Color.WHITE, plugin::closeAll),
            new LinearLayout.LayoutParams(ui.px(52), ui.px(52)));
        column.addView(bar, new LinearLayout.LayoutParams(-1, ui.px(56)));
        stage = new FrameLayout(context);
        column.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(column, new FrameLayout.LayoutParams(-1, -1));
        if (!released) {
            try {
                openWeb(context);
            } catch (RuntimeException e) {
                // Android throws when the WebView is missing or being updated.
                plugin.log("WebView: " + e.getMessage());
                fail(T.s("Der Browser-Baustein von Android ist gerade nicht verfügbar.", "Android's WebView is not available right now."));
            }
        }
        return root;
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void openWeb(Context context) {
        WebView w = new WebView(context);
        web = w;
        w.setBackgroundColor(Color.BLACK);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportMultipleWindows(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false);
        w.addJavascriptInterface(new Bridge(w), "Kiosk");
        // YouTube asks apps to name themselves with their app ID as the address of the page.
        String app = "https://" + context.getPackageName().toLowerCase(Locale.ROOT) + "/";
        w.setWebViewClient(new WebViewClient() {
            /** Keeps everyone on the chosen video. Links to YouTube and elsewhere lead nowhere. */
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return r.isForMainFrame() || !playerHost(r.getUrl());
            }

            /** Second line of defense, should Android not ask above. */
            @Override public void onPageStarted(WebView v, String url, Bitmap icon) {
                if (url == null || url.startsWith(app) || url.startsWith("about:") || url.startsWith("data:")) return;
                v.stopLoading();
                plugin.ui(() -> {
                    if (v != web) return;
                    plugin.log("YouTube tried to leave the player, closed");
                    plugin.stopPlayback();
                });
            }

            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                // Without this answer Android would end the whole app.
                plugin.guard(() -> {
                    if (v == web) fail(T.s("Der Player ist abgestürzt.", "The player crashed."));
                });
                return true;
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            private View full;
            private CustomViewCallback callback;

            /** YouTube's own full screen button. */
            @Override public void onShowCustomView(View v, CustomViewCallback c) {
                plugin.guard(() -> {
                    if (full != null || root == null) {
                        c.onCustomViewHidden();
                        return;
                    }
                    full = v;
                    callback = c;
                    leaveFull = this::onHideCustomView;
                    v.setBackgroundColor(Color.BLACK);
                    root.addView(v, new FrameLayout.LayoutParams(-1, -1));
                });
            }

            @Override public void onHideCustomView() {
                plugin.guard(() -> {
                    if (full == null) return;
                    if (root != null) root.removeView(full);
                    full = null;
                    leaveFull = null;
                    callback.onCustomViewHidden();
                });
            }
        });
        stage.addView(w, new FrameLayout.LayoutParams(-1, -1));
        w.loadDataWithBaseURL(app, YouTube.page(video.id, seconds, Locale.getDefault().getLanguage()),
            "text/html", "UTF-8", null);
    }

    static boolean playerHost(Uri url) {
        String host = url == null ? null : url.getHost();
        if (host == null) return url != null && "about".equals(url.getScheme());
        for (String ok : new String[] {"youtube.com", "youtube-nocookie.com", "google.com", "doubleclick.net"}) {
            if (host.equals(ok) || host.endsWith("." + ok)) return true;
        }
        return false;
    }

    /** What the page reports. Every frame in it can call this, so nothing here does more than note a state. */
    private final class Bridge {
        private final WebView from;

        Bridge(WebView from) {
            this.from = from;
        }

        @JavascriptInterface
        public void event(String kind, String value) {
            plugin.ui(() -> {
                if (!released && from == web) report(String.valueOf(kind), String.valueOf(value));
            });
        }
    }

    private void report(String kind, String value) {
        switch (kind) {
            case "state":
                playing = "1".equals(value) || "3".equals(value);
                root.setKeepScreenOn(playing);
                if ("0".equals(value)) {
                    // Closes before YouTube offers other videos.
                    plugin.stopPlayback();
                    return;
                }
                if ("1".equals(value)) publish("playing");
                else if ("2".equals(value)) publish("paused");
                else if ("3".equals(value)) publish("loading");
                break;
            case "time":
                try {
                    seconds = Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    return;
                }
                long now = SystemClock.elapsedRealtime();
                if (playing && now - lastAwake >= AWAKE_MS) {
                    lastAwake = now;
                    plugin.host.executeCommand("postponeScreensaver", Collections.emptyMap(), (ok, data, error) -> { });
                }
                break;
            case "other":
                // The player went on to a video nobody chose. Only adults may follow it.
                if (viewer.kind != Viewer.Kind.USER || viewer.locks) {
                    plugin.log("YouTube moved on to another video, closed");
                    plugin.stopPlayback();
                }
                break;
            case "error":
                plugin.log("YouTube error " + value.substring(0, Math.min(value.length(), 20)));
                fail(YouTube.errorText(value.substring(0, Math.min(value.length(), 20))));
                break;
            default:
        }
    }

    /** Takes the player away first, since nothing may cover it. */
    private void fail(String text) {
        closeWeb();
        playing = false;
        publish("error");
        if (stage == null) return;
        TextView t = ui.text(text, 18, 500, "onSurface");
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(ui.px(32), 0, ui.px(32), 0);
        stage.addView(t, new FrameLayout.LayoutParams(-1, -1));
    }

    private void script(String code) {
        if (web != null) web.evaluateJavascript("try{" + code + "}catch(e){}", null);
    }

    @Override
    public void toggle() {
        script(playing ? "p.pauseVideo()" : "p.playVideo()");
    }

    @Override
    public void pause() {
        script("p.pauseVideo()");
    }

    @Override
    public void kioskEvent(String event, Map<String, Object> payload) {
        if (released || payload == null) return;
        if ("ks.voice.state".equals(event)) {
            Object state = payload.get("state");
            boolean talking = state != null && !"idle".equals(state);
            script("p.setVolume(" + (talking && plugin.flag("duck") ? 15 : 100) + ")");
        } else if ("ks.screensaver.state".equals(event) && Boolean.TRUE.equals(payload.get("active"))
                || "ks.screen.state".equals(event) && Boolean.FALSE.equals(payload.get("on"))) {
            script("p.pauseVideo()");
        }
    }

    private void publish(String state) {
        if (released || state.equals(published)) return;
        published = state;
        plugin.publishState(state, "YouTube · " + video.title);
    }

    /** In the bar, since nothing may cover YouTube's player. An alert leaves its full screen to show the bar. */
    @Override
    public void lockNotice(String text, boolean alert) {
        if (notice == null) return;
        if (text != null) notice.setText(text);
        notice.setVisibility(text == null ? View.GONE : View.VISIBLE);
        if (alert && !alerted && leaveFull != null) leaveFull.run();
        alerted = alert;
    }

    private void closeWeb() {
        leaveFull = null;
        WebView w = web;
        web = null;
        if (w == null) return;
        if (w.getParent() instanceof FrameLayout) ((FrameLayout) w.getParent()).removeView(w);
        w.stopLoading();
        w.loadUrl("about:blank");
        w.destroy();
    }

    @Override
    public void destroyView(View view) {
        if (view != root) return;
        closeWeb();
        root = null;
        stage = null;
        notice = null;
    }

    @Override
    public void release() {
        if (released) return;
        released = true;
        closeWeb();
    }
}
