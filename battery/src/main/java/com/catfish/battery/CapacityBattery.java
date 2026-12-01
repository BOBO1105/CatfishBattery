package com.catfish.battery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * The capacity group's battery (owner, 2026-12-01: a battery like the 12 V card's, blue, instead of a bar along the
 * bottom): an outlined glyph with a terminal, filled on the nominal energy with what is left (bright), what was used
 * from today's usable window (tint) and what the window lacks against the nominal (ageing, the BMS reserve, cold; dim,
 * at the right end). Shares are 0..1, NaN = unknown. The glyph takes the 12 V glyph's size and left edge when the
 * status page passes them ({@link #place}), so the two batteries stand one above the other.
 */
@android.annotation.SuppressLint("ViewConstructor") // built in code only, with its colours; never inflated from XML
final class CapacityBattery extends View {
    /** The 12 V glyph's design size (PackSchematicView): body 46 x 22, corner 5, terminal 4 x 10, fill inset 3. */
    private static final float W = 46, H = 22;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path clip = new Path();
    private final int remainingColor, usedColor, lossColor, edgeColor;
    private final float fallbackHeight, fallbackRight;
    private double remaining = Double.NaN, used = Double.NaN, loss = Double.NaN;
    private float left = Float.NaN, height = Float.NaN;

    CapacityBattery(Context context, int remainingColor, int usedColor, int lossColor, int edgeColor,
                    float fallbackHeight, float fallbackRight) {
        super(context);
        this.remainingColor = remainingColor; this.usedColor = usedColor; this.lossColor = lossColor; this.edgeColor = edgeColor;
        this.fallbackHeight = fallbackHeight; this.fallbackRight = fallbackRight;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void set(double remaining, double used, double loss) {
        if (same(remaining, this.remaining) && same(used, this.used) && same(loss, this.loss)) return;
        this.remaining = remaining; this.used = used; this.loss = loss;
        invalidate();
    }

    /** The body's left edge in this view's pixels and its height (the 12 V glyph's, on screen). */
    void place(float left, float height) {
        if (Math.abs(left - this.left) < .5f && Math.abs(height - this.height) < .5f) return;
        this.left = left; this.height = height;
        invalidate();
    }

    /** Where the body starts, for the text beside it: the placed edge, or the fallback before the drawing is laid out. */
    float bodyLeft() {
        float h = Float.isNaN(height) ? fallbackHeight : height;
        return Float.isNaN(left) ? getWidth() - fallbackRight - (W + 4) / H * h : left;
    }

    private static boolean same(double a, double b) { return Double.isNaN(a) ? Double.isNaN(b) : Math.abs(a - b) < 1e-4; }

    /**
     * No height of its own: a plain View asked "at most" takes all of it, which in the facts row's wrap_content height
     * pushed the schematic to nothing. The FrameLayout then gives it the capacity cells' height exactly.
     */
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(getDefaultSize(0, widthSpec),
                MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(heightSpec) : 0);
    }

    @Override protected void onDraw(Canvas c) {
        float h = Float.isNaN(height) ? fallbackHeight : height, k = h / H, w = W * k;
        float l = bodyLeft(), t = (getHeight() - h) / 2;
        // the outline and the terminal, as the 12 V glyph draws them
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1, k));
        paint.setColor(edgeColor);
        r.set(l, t, l + w, t + h);
        c.drawRoundRect(r, 5 * k, 5 * k, paint);
        paint.setStyle(Paint.Style.FILL);
        r.set(l + w, t + h / 2 - 5 * k, l + w + 4 * k, t + h / 2 + 5 * k);
        c.drawRoundRect(r, 1.5f * k, 1.5f * k, paint);
        // the fill: left, used, then the loss at the right end, clipped to the inner rounded body
        float il = l + 3 * k, it = t + 3 * k, iw = w - 6 * k, ib = t + h - 3 * k;
        r.set(il, it, il + iw, ib);
        c.save();
        clip.rewind();
        clip.addRoundRect(r, 3 * k, 3 * k, Path.Direction.CW);
        c.clipPath(clip);
        float x = il;
        x = segment(c, x, remaining, remainingColor, iw, it, ib);
        segment(c, x, used, usedColor, iw, it, ib);
        if (Double.isFinite(loss) && loss > 0) {
            paint.setColor(lossColor);
            c.drawRect(il + iw - (float) Math.min(1, loss) * iw, it, il + iw, ib, paint);
        }
        c.restore();
    }

    private float segment(Canvas c, float x, double share, int color, float w, float t, float b) {
        if (!Double.isFinite(share) || share <= 0) return x;
        float end = x + (float) Math.min(1, share) * w;
        paint.setColor(color);
        c.drawRect(x, t, end, b, paint);
        return end;
    }
}
