package com.catfish.battery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * The capacity strip's bar, on the nominal energy: remaining (bright), used from today's usable window (tint) and
 * what the window lacks against the nominal (ageing, the BMS reserve, cold; dim). Shares are 0..1, NaN = unknown.
 */
@android.annotation.SuppressLint("ViewConstructor") // built in code only, with its colours; never inflated from XML
final class CapacityBar extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final android.graphics.Path clip = new android.graphics.Path();
    private final int remainingColor, usedColor, lossColor, trackColor;
    private double remaining = Double.NaN, used = Double.NaN, loss = Double.NaN;

    CapacityBar(Context context, int remainingColor, int usedColor, int lossColor, int trackColor) {
        super(context);
        this.remainingColor = remainingColor; this.usedColor = usedColor; this.lossColor = lossColor; this.trackColor = trackColor;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void set(double remaining, double used, double loss) {
        if (same(remaining, this.remaining) && same(used, this.used) && same(loss, this.loss)) return;
        this.remaining = remaining; this.used = used; this.loss = loss;
        invalidate();
    }

    private static boolean same(double a, double b) { return Double.isNaN(a) ? Double.isNaN(b) : Math.abs(a - b) < 1e-4; }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), radius = h / 2;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(trackColor);
        r.set(0, 0, w, h);
        c.drawRoundRect(r, radius, radius, paint);
        c.save();
        clip.rewind();
        clip.addRoundRect(r, radius, radius, android.graphics.Path.Direction.CW);
        c.clipPath(clip);
        float x = 0;
        x = segment(c, x, remaining, remainingColor, w, h);
        x = segment(c, x, used, usedColor, w, h);
        // the loss sits at the right end: the part of the nominal the BMS does not offer today
        if (Double.isFinite(loss) && loss > 0) {
            paint.setColor(lossColor);
            c.drawRect(w - (float) loss * w, 0, w, h, paint);
        }
        c.restore();
    }

    private float segment(Canvas c, float x, double share, int color, float w, float h) {
        if (!Double.isFinite(share) || share <= 0) return x;
        float end = Math.min(w, x + (float) share * w);
        paint.setColor(color);
        c.drawRect(x, 0, end, h, paint);
        return end;
    }
}
