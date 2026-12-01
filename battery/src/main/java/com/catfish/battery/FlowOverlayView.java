package com.catfish.battery;

import android.animation.ValueAnimator;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.animation.LinearInterpolator;

import org.json.JSONObject;

/** Moving dots over the static pack schematic. */
final class FlowOverlayView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] xy = new float[2];
    private final ValueAnimator animator = ValueAnimator.ofFloat(0, 1);
    private final ContentObserver durationScale = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) {
            readDurationScale();
        }
    };
    private UiPalette palette;
    private boolean allowMotion;
    private boolean running, reverseHv, v2l;
    private int routes;
    private float phase;

    FlowOverlayView(Context context) {
        super(context);
        palette = UiPalette.of(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        animator.setDuration(1400);
        animator.setInterpolator(new LinearInterpolator());
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.addUpdateListener(animation -> {
            phase = animation.getAnimatedFraction();
            invalidate();
        });
    }

    void setData(JSONObject batteryData) {
        int active = 0;
        boolean reverse = false;
        if (batteryData != null && Boolean.TRUE.equals(batteryData.opt("streamConnected"))) {
            JSONObject flow = batteryData.optJSONObject("flow");
            double amps = number(batteryData, "battCurrentA");
            boolean plugged = FlowGeometry.plugged(number(flow, "obcHandle"), number(flow, "dcHandle"));
            active = FlowGeometry.activeRoutes(amps, plugged, Boolean.TRUE.equals(batteryData.opt("dcdcOn")));
            reverse = (active & (1 << FlowGeometry.HV)) != 0 && amps < 0;
        }
        boolean out = SchematicReadings.inlet(batteryData) == SchematicReadings.INLET_V2L;
        if (out) active |= 1 << FlowGeometry.CHARGER; // power out through the inlet: card -> inlet, blue
        if (active == routes && reverse == reverseHv && out == v2l) return;
        v2l = out;
        routes = active;
        reverseHv = reverse;
        updateAnimation();
    }

    private static double number(JSONObject object, String key) {
        Object value = object == null ? null : object.opt(key);
        return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN;
    }

    void setRunning(boolean running) {
        if (this.running == running) return;
        this.running = running;
        updateAnimation();
    }

    void setNight(boolean night) {
        palette = UiPalette.of(night);
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getContext().getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, durationScale);
        readDurationScale();
    }

    @Override protected void onDetachedFromWindow() {
        getContext().getContentResolver().unregisterContentObserver(durationScale);
        animator.cancel();
        super.onDetachedFromWindow();
    }

    private void readDurationScale() {
        allowMotion = Settings.Global.getFloat(getContext().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1) > 0;
        updateAnimation();
    }

    private void updateAnimation() {
        if (running && routes != 0 && isAttachedToWindow() && allowMotion) {
            if (!animator.isStarted()) animator.start();
        } else {
            animator.cancel();
        }
        invalidate();
    }

    // Comets (2026-12, owner found the two dots plain): every route runs at one speed in design units, so short wires
    // no longer crawl while long ones race; each comet is a bright head with a fading tail, faded in and out at the
    // ends of its wire; a faint glow lies along live wires. Still no allocation per frame.
    private static final float SPEED = 80f, SPACING = 70f, TAIL = 26f;
    private static final int TAIL_DOTS = 9;
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wire = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path[] wires = new android.graphics.Path[FlowGeometry.CHARGER + 1];
    private final long epoch = android.os.SystemClock.uptimeMillis();

    {
        halo.setMaskFilter(new android.graphics.BlurMaskFilter(6, android.graphics.BlurMaskFilter.Blur.NORMAL));
        wire.setStyle(Paint.Style.STROKE);
        wire.setStrokeWidth(7);
        wire.setStrokeCap(Paint.Cap.ROUND);
        wire.setMaskFilter(new android.graphics.BlurMaskFilter(4, android.graphics.BlurMaskFilter.Blur.NORMAL));
        for (int route = 0; route < wires.length; route++) {
            float[] p = FlowGeometry.points(route);
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(p[0], p[1]);
            for (int i = 2; i < p.length; i += 2) path.lineTo(p[i], p[i + 1]);
            wires[route] = path;
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!running || routes == 0) return;
        float scale = FlowGeometry.scale(getWidth(), getHeight());
        canvas.save();
        canvas.translate(FlowGeometry.originX(getWidth(), scale), FlowGeometry.originY(getHeight(), scale));
        canvas.scale(scale, scale);
        boolean moving = animator.isStarted();
        boolean charging = !v2l && (routes & (1 << FlowGeometry.CHARGER)) != 0;
        float travelled = moving ? (android.os.SystemClock.uptimeMillis() - epoch) / 1000f * SPEED : 0;
        int drawn = FlowGeometry.drawn(routes);
        for (int route = 0; route <= FlowGeometry.CHARGER; route++) {
            if ((drawn & (1 << route)) == 0) continue;
            // towards the pack: regen and charging on the pack wire
            boolean reverse = route == FlowGeometry.HV && (reverseHv || charging) || route == FlowGeometry.CHARGER && v2l;
            int color = route == FlowGeometry.CHARGER && v2l ? SchematicReadings.V2L_BLUE
                    : route == FlowGeometry.CHARGER || reverse ? palette.good : palette.accent;
            wire.setColor((color & 0xffffff) | (palette.night ? 0x40000000 : 0x2a000000));
            canvas.drawPath(wires[route], wire);
            float length = FlowGeometry.length(route), tail = Math.min(TAIL, length * 0.7f);
            float spacing = Math.max(SPACING, length * 0.5f + tail);
            if (!moving) { comet(canvas, route, length * 0.6f, length, tail, reverse, color); continue; }
            for (float head = travelled % spacing; head < length + tail; head += spacing) {
                comet(canvas, route, head, length, tail, reverse, color);
            }
        }
        canvas.restore();
        if (moving) postInvalidateOnAnimation();
    }

    /** A comet whose head is {@code head} units along the route (from its start, or its end when reversed). */
    private void comet(Canvas canvas, int route, float head, float length, float tail, boolean reverse, int color) {
        paint.setStyle(Paint.Style.FILL);
        for (int k = TAIL_DOTS; k >= 0; k--) {
            float d = head - k * tail / TAIL_DOTS;
            if (d < 0 || d > length) continue;
            float along = 1 - k / (float) (TAIL_DOTS + 1);
            float edge = Math.min(1, Math.min(d, length - d) / 8f); // fade in and out at the wire's ends
            float alpha = along * along * edge;
            FlowGeometry.position(route, reverse ? 1 - d / length : d / length, xy);
            if (k == 0) {
                halo.setColor((color & 0xffffff) | ((int) (150 * edge) << 24));
                canvas.drawCircle(xy[0], xy[1], 9, halo);
                paint.setColor((mix(color, 0xffffffff, 0.45f) & 0xffffff) | ((int) (255 * edge) << 24));
                canvas.drawCircle(xy[0], xy[1], 4.2f, paint);
            } else {
                paint.setColor((color & 0xffffff) | ((int) (200 * alpha) << 24));
                canvas.drawCircle(xy[0], xy[1], 3.6f * (0.45f + 0.55f * along), paint);
            }
        }
    }

    private static int mix(int a, int b, float k) {
        int r = Math.round(((a >> 16) & 255) * (1 - k) + ((b >> 16) & 255) * k);
        int g = Math.round(((a >> 8) & 255) * (1 - k) + ((b >> 8) & 255) * k);
        int bl = Math.round((a & 255) * (1 - k) + (b & 255) * k);
        return 0xff000000 | (r << 16) | (g << 8) | bl;
    }
}
