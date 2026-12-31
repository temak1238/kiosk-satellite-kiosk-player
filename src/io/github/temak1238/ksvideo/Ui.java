// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.content.Context;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;
import me.jxl.kiosk.plugins.KsTheme;

/** Building blocks shared by the library and the player. */
final class Ui {
    final Context context;
    final VideoPlugin plugin;
    final KsTheme theme;

    Ui(Context context, VideoPlugin plugin, KsTheme theme) {
        this.context = context;
        this.plugin = plugin;
        this.theme = theme;
    }

    int px(float dp) {
        return theme.px(dp);
    }

    LinearLayout box(boolean vertical) {
        LinearLayout l = new LinearLayout(context);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        return l;
    }

    TextView text(String text, float sp, int weight, String role) {
        TextView v = new TextView(context);
        v.setText(text);
        theme.styleText(v, sp, weight, role);
        return v;
    }

    TextView line(String text, float sp, int weight, String role) {
        TextView v = text(text, sp, weight, role);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        return v;
    }

    TextView button(String text, boolean filled, Runnable action) {
        TextView v = new TextView(context);
        v.setText(text);
        theme.stylePill(v, filled);
        if (!filled) {
            GradientDrawable quiet = new GradientDrawable();
            quiet.setCornerRadius(px(100));
            quiet.setColor(theme.color("surfaceContainerHigh"));
            v.setBackground(quiet);
            v.setTextColor(theme.color("onSurface"));
        }
        v.setMaxLines(1);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(px(320));
        plugin.onClick(v, action);
        return v;
    }

    ImageView icon(String name, String label, int sizeDp, int color, Runnable action) {
        ImageView v = new ImageView(context);
        Drawable d = theme.icon(name, "onSurface");
        if (d != null) {
            d.setTint(color);
            v.setImageDrawable(d);
        }
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = px(12);
        v.setPadding(pad, pad, pad, pad);
        v.setMinimumWidth(px(sizeDp));
        v.setContentDescription(label);
        plugin.onClick(v, action);
        return v;
    }

    static LinearLayout.LayoutParams at(int width, int height, int left, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(width, height);
        lp.leftMargin = left;
        lp.topMargin = top;
        return lp;
    }

    /** A picture with round corners over a plain background. */
    ImageView picture() {
        ImageView v = new ImageView(context);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setBackgroundColor(theme.color("surfaceContainerHigh"));
        int radius = px(12);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        v.setClipToOutline(true);
        return v;
    }

    interface Pick {
        void picked(int index);
    }

    /** A list to choose from, drawn over the given parent. Closes on a choice or a tap beside it. */
    void sheet(FrameLayout parent, String title, List<String> choices, int current, Pick pick) {
        FrameLayout shade = new FrameLayout(context);
        shade.setBackgroundColor(0x99000000);
        Runnable close = () -> parent.removeView(shade);
        plugin.onClick(shade, close);
        ScrollView scroll = new ScrollView(context);
        scroll.setBackground(theme.card());
        LinearLayout list = box(true);
        list.setPadding(px(12), px(16), px(12), px(12));
        TextView head = text(title, 18, 600, "onSurface");
        head.setPadding(px(12), 0, px(12), px(8));
        list.addView(head);
        for (int i = 0; i < choices.size(); i++) {
            int index = i;
            TextView row = text(choices.get(i), 16, i == current ? 600 : 400, i == current ? "primary" : "onSurface");
            row.setBackground(theme.tappableRow(i == current));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(px(48));
            row.setPadding(px(12), px(8), px(12), px(8));
            plugin.onClick(row, () -> {
                close.run();
                if (index != current) pick.picked(index);
            });
            list.addView(row, at(-1, -2, 0, px(4)));
        }
        scroll.addView(list, new ViewGroup.LayoutParams(-1, -2));
        scroll.setClickable(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            Math.min(px(420), parent.getWidth() - px(32)), -2, Gravity.CENTER);
        lp.topMargin = px(24);
        lp.bottomMargin = px(24);
        shade.addView(scroll, lp);
        shade.setTag("sheet");
        parent.addView(shade, new FrameLayout.LayoutParams(-1, -1));
    }

    static boolean closeSheet(FrameLayout parent) {
        View top = parent.getChildCount() == 0 ? null : parent.getChildAt(parent.getChildCount() - 1);
        if (top == null || !"sheet".equals(top.getTag())) return false;
        parent.removeView(top);
        return true;
    }

    static String time(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
            : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    static String minutes(long ms) {
        long m = Math.max(1, Math.round(ms / 60000.0));
        return m >= 60 ? m / 60 + " h " + m % 60 + " min" : m + " min";
    }
}
