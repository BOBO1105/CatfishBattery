package com.catfish.battery;

import java.util.Locale;

/**
 * The rated range at 100 %, estimated from the car alone: the latest rated-condition remaining range
 * (DstEstimdToEmptyForDrvgElecPred) kept per whole SOC percent, and a straight line fitted through them, read at 100 %.
 * A line, not remaining / SOC: the car's figure need not reach 0 km at 0 % (269 km at 60 % on the car would give
 * 448 km by the ratio). Readings follow the pack as it ages: a newer one replaces its percent, and any older than
 * MAX_AGE_MS are dropped. No estimate until the points span SPAN_MIN SOC points; the pages then show nothing.
 * Pure (no Android) and thread-safe.
 */
final class RatedRangeEstimate {
    static final int SOC_MIN = 10, POINTS_MIN = 5, SPAN_MIN = 20;
    static final long MAX_AGE_MS = 60L * 86_400_000L;

    private final double[] km = new double[101];
    private final long[] at = new long[101];

    RatedRangeEstimate() { java.util.Arrays.fill(km, Double.NaN); }

    /** One reading; true when it changed a point (worth saving). Under SOC_MIN the car's figure bends towards its reserve. */
    synchronized boolean observe(double soc, double remainKm, long ts) {
        if (!Double.isFinite(soc) || !Double.isFinite(remainKm) || soc < SOC_MIN || soc > 100 || remainKm <= 0 || remainKm > 2000) return false;
        int i = (int) Math.round(soc);
        boolean changed = km[i] != remainKm;
        km[i] = remainKm;
        at[i] = ts;
        return changed;
    }

    /** Whole km at 100 %, or 0 without enough spread, with a line that does not rise with SOC, or outside 50 .. 2000 km. */
    synchronized int km(long now) {
        double[] f = fit(now);
        return f == null ? 0 : (int) Math.round(f[1]);
    }

    /** Rated km per 100 SOC points (the line's slope x 100): what a SOC drop costs in rated km; NaN like {@link #km}. */
    synchronized double kmPer100Soc(long now) {
        double[] f = fit(now);
        return f == null ? Double.NaN : f[0] * 100;
    }

    /** {slope, km at 100 %}, or null. */
    private double[] fit(long now) {
        double n = 0, sx = 0, sy = 0, sxx = 0, sxy = 0;
        int lo = 101, hi = -1;
        for (int i = SOC_MIN; i <= 100; i++) {
            if (Double.isNaN(km[i]) || now - at[i] > MAX_AGE_MS) continue;
            n++; sx += i; sy += km[i]; sxx += (double) i * i; sxy += i * km[i];
            lo = Math.min(lo, i); hi = Math.max(hi, i);
        }
        if (n < POINTS_MIN || hi - lo < SPAN_MIN) return null;
        double slope = (n * sxy - sx * sy) / (n * sxx - sx * sx);
        if (!(slope > 0)) return null;
        double full = (sy - slope * sx) / n + slope * 100;
        return full >= 50 && full <= 2000 ? new double[] { slope, full } : null;
    }

    /** "soc:km:ts;…" for prefs. */
    synchronized String save() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i <= 100; i++) {
            if (Double.isNaN(km[i])) continue;
            if (b.length() > 0) b.append(';');
            b.append(i).append(':').append(String.format(Locale.ROOT, "%.0f", km[i])).append(':').append(at[i]);
        }
        return b.toString();
    }

    synchronized void load(String saved) {
        java.util.Arrays.fill(km, Double.NaN);
        if (saved == null) return;
        for (String point : saved.split(";")) {
            String[] p = point.split(":");
            if (p.length != 3) continue;
            try {
                int i = Integer.parseInt(p[0]);
                if (i < 0 || i > 100) continue;
                km[i] = Double.parseDouble(p[1]);
                at[i] = Long.parseLong(p[2]);
            } catch (NumberFormatException ignored) { }
        }
    }
}
