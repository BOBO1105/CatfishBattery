package com.catfish.battery;

/**
 * Pack energy from the power read once a second (owner, 2026-12-01). Ten-second samples of a pack power that swings
 * between -30 and +60 kW in a few seconds put a short trip's energy 15-45 % off (18:20-18:46: 1.36 kWh against
 * 1.56 / 1.86 from the BMS); one-second steps of the cached voltage x current (no I/O, the channels keep them fresh)
 * follow the drive closely. Trapezoids over steps up to MAX_STEP_MS; a longer gap (head unit asleep, data lost)
 * counts nothing. Energy out of the pack and back in are kept apart. Pure and thread-safe.
 */
final class PowerIntegrator {
    static final long MAX_STEP_MS = 5_000L;

    private long lastTs = Long.MIN_VALUE;
    private double lastKw = Double.NaN;
    private double outWh, inWh;
    private long coveredMs;

    /** One reading: power in kW (+ out of the pack), or null / NaN when unknown. */
    synchronized void add(long ts, Double kw) {
        double now = kw == null ? Double.NaN : kw;
        if (Double.isFinite(now) && Double.isFinite(lastKw) && ts > lastTs && ts - lastTs <= MAX_STEP_MS) {
            long dt = ts - lastTs;
            double wh = (lastKw + now) / 2d * dt / 3600d;
            if (wh > 0) outWh += wh; else inWh -= wh;
            coveredMs += dt;
        }
        lastTs = ts;
        lastKw = now;
    }

    /** {out Wh, in Wh, covered ms} since this integrator started; monotonic, for deltas between readers' ticks. */
    synchronized double[] totals() { return new double[] { outWh, inWh, coveredMs }; }
}
