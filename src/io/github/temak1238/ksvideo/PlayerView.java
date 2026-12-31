// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.media3.common.text.CueGroup;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import me.jxl.kiosk.plugins.KsTheme;

/** The full screen picture with controls that hide by themselves. The playback goes on without this view. */
@SuppressLint("ViewConstructor")
final class PlayerView extends FrameLayout implements Playback.Listener {
    private static final long HIDE_MS = 4000;

    private final VideoPlugin plugin;
    private final Playback playback;
    private final Ui ui;
    private final TextureView surface;
    private final CueView cues;
    private final ProgressBar spinner;
    private final TextView message;
    private final FrameLayout controls;
    private final ImageView playPause;
    private final TextView clock;
    private final TextView end;
    private final SeekBar seek;
    private final TextView skip;
    private final TextView notice;
    private Playback.Skip shownSkip = Playback.Skip.NOTHING;
    /** Offers the next episode after the end. */
    private LinearLayout card;
    private TextView cardText;
    private boolean dragging;
    private boolean shownPlaying = true;
    private int hideId;

    PlayerView(Context context, VideoPlugin plugin, KsTheme theme, Playback playback) {
        super(context);
        this.plugin = plugin;
        this.playback = playback;
        ui = new Ui(context, plugin, theme);
        setBackgroundColor(Color.BLACK);

        surface = new TextureView(context);
        addView(surface, new LayoutParams(-1, -1, Gravity.CENTER));
        cues = new CueView(context);
        addView(cues, new LayoutParams(-1, -1, Gravity.CENTER));
        spinner = new ProgressBar(context);
        addView(spinner, new LayoutParams(ui.px(64), ui.px(64), Gravity.CENTER));
        message = ui.text("", 16, 500, "onSurface");
        message.setTextColor(Color.WHITE);
        message.setGravity(Gravity.CENTER);
        LayoutParams mlp = new LayoutParams(-1, -2, Gravity.CENTER);
        mlp.topMargin = ui.px(84);
        mlp.leftMargin = mlp.rightMargin = ui.px(40);
        addView(message, mlp);

        controls = new FrameLayout(context);
        controls.setBackgroundColor(0x66000000);
        LinearLayout top = ui.box(false);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(ui.px(20), ui.px(4), ui.px(8), 0);
        TextView title = ui.line(playback.item.fullTitle(), 18, 500, "onSurface");
        title.setTextColor(Color.WHITE);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        end = ui.line("", 14, 400, "onSurface");
        end.setTextColor(0xFFDDDDDD);
        top.addView(end, Ui.at(-2, -2, ui.px(16), 0));
        // On the right and in this order, as in every Kiosk Satellite view.
        top.addView(ui.icon("mdi:arrow-left", T.s("Zurück", "Back"), 52, Color.WHITE, plugin::stopPlayback),
            Ui.at(ui.px(52), ui.px(52), ui.px(12), 0));
        top.addView(ui.icon("mdi:close", T.s("Schließen", "Close"), 52, Color.WHITE, plugin::closeAll),
            new LinearLayout.LayoutParams(ui.px(52), ui.px(52)));
        controls.addView(top, new LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout middle = ui.box(false);
        middle.setGravity(Gravity.CENTER);
        middle.addView(ui.icon("mdi:rewind-30", T.s("30 Sekunden zurück", "Back 30 seconds"), 72, Color.WHITE,
            () -> skip(-30_000)), new LinearLayout.LayoutParams(ui.px(72), ui.px(72)));
        playPause = ui.icon("mdi:pause", "Pause", 88, theme.color("onPrimary"), () -> {
            playback.toggle();
            wake();
        });
        GradientDrawable round = new GradientDrawable();
        round.setShape(GradientDrawable.OVAL);
        round.setColor(theme.color("primary"));
        playPause.setBackground(round);
        int inner = ui.px(22);
        playPause.setPadding(inner, inner, inner, inner);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ui.px(88), ui.px(88));
        plp.leftMargin = plp.rightMargin = ui.px(36);
        middle.addView(playPause, plp);
        middle.addView(ui.icon("mdi:fast-forward-30", T.s("30 Sekunden vor", "Forward 30 seconds"), 72, Color.WHITE,
            () -> skip(30_000)), new LinearLayout.LayoutParams(ui.px(72), ui.px(72)));
        controls.addView(middle, new LayoutParams(-2, -2, Gravity.CENTER));

        LinearLayout bottom = ui.box(true);
        bottom.setPadding(ui.px(20), 0, ui.px(20), ui.px(14));
        seek = new SeekBar(context);
        theme.styleSlider(seek);
        seek.setMax(1000);
        bottom.addView(seek, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout row = ui.box(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        clock = ui.line("", 14, 400, "onSurface");
        clock.setTextColor(Color.WHITE);
        // On a phone held upright the buttons need the whole row.
        if (context.getResources().getDisplayMetrics().widthPixels < ui.px(480)) {
            bottom.addView(clock, new LinearLayout.LayoutParams(-1, -2));
            row.setGravity(Gravity.CENTER);
        } else {
            row.addView(clock, new LinearLayout.LayoutParams(0, -2, 1));
        }
        row.addView(ui.button(T.s("Ton", "Audio"), false, () -> tracks(Item.AUDIO)), Ui.at(-2, -2, ui.px(8), 0));
        row.addView(ui.button(T.s("Untertitel", "Subtitles"), false, () -> tracks(Item.SUBTITLE)), Ui.at(-2, -2, ui.px(8), 0));
        row.addView(ui.button(T.s("Qualität", "Quality"), false, this::quality), Ui.at(-2, -2, ui.px(8), 0));
        bottom.addView(row, new LinearLayout.LayoutParams(-1, -2));
        controls.addView(bottom, new LayoutParams(-1, -2, Gravity.BOTTOM));
        addView(controls, new LayoutParams(-1, -1));

        skip = ui.button("", true, playback::skipNow);
        skip.setVisibility(GONE);
        LayoutParams slp = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        // Above the row of buttons, which may show at the same time.
        slp.setMargins(0, 0, ui.px(20), ui.px(124));
        addView(skip, slp);

        notice = ui.line("", 16, 600, "onSurface");
        notice.setTextColor(Color.WHITE);
        notice.setPadding(ui.px(18), ui.px(10), ui.px(18), ui.px(10));
        GradientDrawable dark = new GradientDrawable();
        dark.setCornerRadius(ui.px(100));
        dark.setColor(0xE6202020);
        notice.setBackground(dark);
        notice.setVisibility(GONE);
        LayoutParams nlp = new LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        nlp.topMargin = ui.px(64);
        addView(notice, nlp);

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) clock.setText(times(playback.duration() * progress / 1000));
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                hideId++;
            }

            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                plugin.guard(() -> playback.seek(playback.duration() * bar.getProgress() / 1000));
                wake();
            }
        });
        plugin.onClick(this, () -> {
            if (controls.getVisibility() == VISIBLE && playback.playing()) hide();
            else wake();
        });
        playback.attach(this, surface);
        wake();
    }

    private void skip(long by) {
        playback.seek(playback.position() + by);
        wake();
    }

    private void offerNext() {
        controls.setVisibility(GONE);
        skip.setVisibility(GONE);
        spinner.setVisibility(GONE);
        message.setVisibility(GONE);
        cues.setVisibility(GONE);
        if (card == null) {
            FrameLayout shade = new FrameLayout(getContext());
            shade.setBackgroundColor(0xE6000000);
            shade.setClickable(true);
            card = ui.box(true);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView still = ui.picture();
            int w = Math.min(ui.px(360), Math.max(ui.px(160), getWidth() - ui.px(80)));
            // Low screens need the height for the buttons.
            if (getHeight() > 0) w = Math.min(w, Math.max(ui.px(120), (getHeight() - ui.px(220)) * 16 / 9));
            card.addView(still, new LinearLayout.LayoutParams(w, w * 9 / 16));
            plugin.images.load(still, playback.next.thumb, 480, 270);
            TextView title = ui.line(playback.next.shortNumber() + " · " + playback.next.title, 20, 600, "onSurface");
            title.setTextColor(Color.WHITE);
            title.setGravity(Gravity.CENTER);
            card.addView(title, Ui.at(-1, -2, 0, ui.px(16)));
            cardText = ui.text("", 16, 400, "onSurface");
            cardText.setTextColor(0xFFDDDDDD);
            cardText.setGravity(Gravity.CENTER);
            card.addView(cardText, Ui.at(-1, -2, 0, ui.px(6)));
            LinearLayout row = ui.box(false);
            row.addView(ui.button(T.s("Abspielen", "Play"), true, () -> plugin.playNext(playback, true)));
            row.addView(ui.button(T.s("Beenden", "Stop"), false, plugin::stopPlayback), Ui.at(-2, -2, ui.px(12), 0));
            card.addView(row, Ui.at(-2, -2, 0, ui.px(18)));
            LayoutParams lp = new LayoutParams(-1, -2, Gravity.CENTER);
            lp.leftMargin = lp.rightMargin = ui.px(24);
            shade.addView(card, lp);
            addView(shade, new LayoutParams(-1, -1));
            notice.bringToFront();
        }
        cardText.setText(playback.asking ? T.s("Schaust du noch?", "Are you still watching?")
            : T.s("Nächste Folge in ", "Next episode in ") + playback.secondsToNext() + " s");
    }

    private void wake() {
        controls.setVisibility(VISIBLE);
        int id = ++hideId;
        plugin.later(() -> {
            if (id == hideId && playback.playing() && !playback.busy()) hide();
            else if (id == hideId && playback.playing()) wake();
        }, HIDE_MS);
        changed();
    }

    private void hide() {
        hideId++;
        controls.setVisibility(GONE);
    }

    private void tracks(int type) {
        List<Item.Stream> streams = new ArrayList<>();
        List<String> names = new ArrayList<>();
        int current = -1;
        if (type == Item.SUBTITLE) {
            streams.add(null);
            names.add(T.s("Aus", "Off"));
            current = 0;
        }
        for (Item.Stream s : playback.item.streams) {
            if (s.type != type) continue;
            if (s.selected) current = streams.size();
            streams.add(s);
            names.add(s.title);
        }
        ui.sheet(this, type == Item.AUDIO ? T.s("Tonspur", "Audio track") : T.s("Untertitel", "Subtitles"), names, current,
            i -> playback.selectStream(type, streams.get(i) == null ? 0 : streams.get(i).id));
    }

    private void quality() {
        List<String> names = new ArrayList<>();
        names.add(T.s("Automatisch", "Automatic"));
        for (Plan.Quality q : Plan.QUALITIES) names.add(q.label);
        ui.sheet(this, T.s("Qualität", "Quality"), names, Plan.QUALITIES.indexOf(playback.plan.quality) + 1,
            i -> playback.setQuality(i == 0 ? null : Plan.QUALITIES.get(i - 1)));
    }

    private String times(long at) {
        return Ui.time(at) + " / " + Ui.time(playback.duration());
    }

    @Override
    public void changed() {
        boolean playing = playback.playing();
        setKeepScreenOn(playing);
        if (playback.ended) {
            offerNext();
            return;
        }
        Playback.Skip what = playback.skip();
        skip.setVisibility(what == Playback.Skip.NOTHING ? GONE : VISIBLE);
        if (what != shownSkip) {
            shownSkip = what;
            skip.setText(what == Playback.Skip.INTRO ? T.s("Intro überspringen", "Skip intro")
                : what == Playback.Skip.CREDITS ? T.s("Abspann überspringen", "Skip credits") : T.s("Nächste Folge", "Next episode"));
        }
        if (playing != shownPlaying) {
            shownPlaying = playing;
            Drawable d = ui.theme.icon(playing ? "mdi:pause" : "mdi:play", "onPrimary");
            playPause.setImageDrawable(d);
            playPause.setContentDescription(playing ? "Pause" : T.s("Abspielen", "Play"));
            if (!playing) controls.setVisibility(VISIBLE);
        }
        boolean busy = playback.busy();
        spinner.setVisibility(busy ? VISIBLE : GONE);
        playPause.setVisibility(busy ? INVISIBLE : VISIBLE);
        String text = !playback.problem.isEmpty() ? playback.problem
            : busy && !playback.plan.direct() ? T.s("Der Server bereitet das Video vor …", "The server prepares the video …") : "";
        message.setText(text);
        message.setVisibility(text.isEmpty() ? GONE : VISIBLE);
        long duration = playback.duration();
        if (!dragging) {
            clock.setText(times(playback.position()));
            seek.setProgress(duration > 0 ? (int) (playback.position() * 1000 / duration) : 0);
        }
        if (duration > 0) {
            end.setText(T.s("endet um ", "ends at ") + DateFormat.getTimeFormat(getContext())
                .format(new Date(System.currentTimeMillis() + duration - playback.position())));
        }
        fit();
    }

    @Override
    public void cues(CueGroup group) {
        cues.show(group.cues);
    }

    @Override
    public void lockNotice(String text, boolean alert) {
        boolean show = text != null && (alert || controls.getVisibility() == VISIBLE);
        if (show) notice.setText(text);
        notice.setVisibility(show ? VISIBLE : GONE);
    }

    /** Sizes the picture to the largest area with the right shape. */
    private void fit() {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0 || playback.aspect <= 0) return;
        boolean wide = playback.aspect > (float) w / h;
        int nw = wide ? w : Math.round(h * playback.aspect);
        int nh = wide ? Math.round(w / playback.aspect) : h;
        LayoutParams lp = (LayoutParams) surface.getLayoutParams();
        if (lp.width == nw && lp.height == nh) return;
        lp.width = nw;
        lp.height = nh;
        surface.setLayoutParams(lp);
        LayoutParams clp = (LayoutParams) cues.getLayoutParams();
        clp.width = nw;
        clp.height = nh;
        cues.setLayoutParams(clp);
    }

    /** Every touch shows that somebody is still there. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) plugin.touched();
        return super.dispatchTouchEvent(e);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        plugin.ui(this::fit);
    }

    void detach() {
        hideId++;
        playback.detach(surface);
    }
}
