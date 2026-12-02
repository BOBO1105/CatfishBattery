package com.catfish.battery;

import java.util.Locale;

/**
 * Tenths of a km between the steps of a whole-km odometer (1.9.4). The DX11 reports PERF_ODOMETER in whole km and has
 * no CAN 0.1 km feed, so a 3 km trip could read 2 or 4 km. The speed is integrated (trapezoids, one-second readings)
 * from the moment the counter steps to a new km; the counter itself stays the authority: the fraction is held below
 * CAP until the car counts the next km, and resets there. Before the first observed step ("unanchored": a new
 * install, or the car moved while the app was off) the tenth is not known, and the whole km is all it says. Pure and
 * thread-safe; the state survives a restart through {@link #state()}.
 */
final class OdometerRefiner {
    /** The fraction shown never reaches the next km before the car counts it (one decimal place). */
    static final double CAP = 0.9;
    static final long MAX_STEP_MS = 5_000L;

    static final OdometerRefiner SHARED = new OdometerRefiner();

    private double whole = Double.NaN, frac;
    private boolean anchored;
    private long lastTs = Long.MIN_VALUE, lastWholeTs = Long.MIN_VALUE;
    private double lastKmh = Double.NaN;

    /** One reading: the speed (km/h, NaN when unknown) and the whole-km odometer (NaN when unknown). */
    synchronized void update(long ts, double kmh, double wholeKm) {
        if (Double.isFinite(kmh) && Double.isFinite(lastKmh) && ts > lastTs && ts - lastTs <= MAX_STEP_MS && Double.isFinite(whole))
            frac += Math.max(0, (lastKmh + kmh) / 2d) * (ts - lastTs) / 3_600_000d;
        lastTs = ts;
        lastKmh = kmh;
        if (!Double.isFinite(wholeKm) || wholeKm < 0) return;
        double w = Math.floor(wholeKm);
        boolean watched = lastWholeTs != Long.MIN_VALUE && ts - lastWholeTs <= MAX_STEP_MS;
        lastWholeTs = ts;
        if (!Double.isFinite(whole)) { whole = w; frac = 0; anchored = false; return; }
        if (w == whole) return;
        // A step seen live puts the car at the new km now; a step across a gap (asleep, a restart) or a counter going
        // back leaves the tenth unknown.
        anchored = watched && w > whole && w - whole <= 1;
        whole = w;
        frac = 0;
    }

    /**
     * The odometer with its tenth for the car's whole-km {@code wholeKm}; that value itself when not tracked or before
     * the counter's first observed step (the tenth would be a guess).
     */
    synchronized double refined(double wholeKm) {
        if (!Double.isFinite(wholeKm)) return Double.NaN;
        if (!anchored || !Double.isFinite(whole) || Math.floor(wholeKm) != whole) return wholeKm;
        return whole + Math.min(frac, CAP);
    }

    /** The tenth sits on an observed step of the counter (not only counted from a start mid-km). */
    synchronized boolean anchored() { return anchored; }

    /** "whole,frac,anchored" for a restart; empty before the first reading. */
    synchronized String state() {
        return Double.isFinite(whole) ? String.format(Locale.ROOT, "%.0f,%.4f,%d", whole, frac, anchored ? 1 : 0) : "";
    }

    /** Restores {@link #state()}. The next reading keeps it only while the counter still shows the same km. */
    synchronized void restore(String state) {
        if (state == null) return;
        String[] p = state.trim().split(",", -1);
        if (p.length < 3) return;
        try {
            double w = Double.parseDouble(p[0]), f = Double.parseDouble(p[1]);
            if (!(w >= 0) || !(f >= 0) || f > 1.5) return;
            whole = w;
            frac = f;
            anchored = "1".equals(p[2].trim());
            lastTs = Long.MIN_VALUE;
            lastWholeTs = Long.MIN_VALUE;
            lastKmh = Double.NaN;
        } catch (NumberFormatException ignored) { }
    }

    /** Test hook. */
    synchronized void reset() {
        whole = Double.NaN; frac = 0; anchored = false;
        lastTs = Long.MIN_VALUE; lastWholeTs = Long.MIN_VALUE; lastKmh = Double.NaN;
    }
}
