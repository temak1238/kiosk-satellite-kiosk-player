// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;
import androidx.media3.common.text.Cue;
import java.util.Collections;
import java.util.List;

/** Draws subtitles: text at the bottom with an outline, picture subtitles where the file puts them. */
final class CueView extends View {
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint bitmaps = new Paint(Paint.FILTER_BITMAP_FLAG);
    private List<Cue> cues = Collections.emptyList();

    CueView(Context context) {
        super(context);
    }

    void show(List<Cue> next) {
        cues = next;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) return;
        paint.setTextSize(h * 0.055f);
        float bottom = h * 0.94f;
        for (int i = cues.size() - 1; i >= 0; i--) {
            Cue c = cues.get(i);
            if (c.bitmap != null) picture(canvas, c, c.bitmap, w, h);
            else if (c.text != null && c.text.length() > 0) bottom = text(canvas, c.text.toString().trim(), w, bottom);
        }
    }

    private float text(Canvas canvas, String text, int w, float bottom) {
        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, (int) (w * 0.86f))
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build();
        float top = bottom - layout.getHeight();
        canvas.save();
        canvas.translate(w * 0.07f, top);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(paint.getTextSize() * 0.14f);
        paint.setColor(Color.BLACK);
        layout.draw(canvas);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        layout.draw(canvas);
        canvas.restore();
        return top;
    }

    private void picture(Canvas canvas, Cue c, Bitmap b, int w, int h) {
        float width = c.size == Cue.DIMEN_UNSET ? w * 0.6f : c.size * w;
        float height = c.bitmapHeight == Cue.DIMEN_UNSET ? width * b.getHeight() / b.getWidth() : c.bitmapHeight * h;
        float x = c.position == Cue.DIMEN_UNSET ? (w - width) / 2 : c.position * w - anchor(c.positionAnchor, width);
        float y = c.line == Cue.DIMEN_UNSET ? h * 0.94f - height : c.line * h - anchor(c.lineAnchor, height);
        canvas.drawBitmap(b, null, new RectF(x, y, x + width, y + height), bitmaps);
    }

    private static float anchor(int type, float size) {
        return type == Cue.ANCHOR_TYPE_END ? size : type == Cue.ANCHOR_TYPE_MIDDLE ? size / 2 : 0;
    }
}
