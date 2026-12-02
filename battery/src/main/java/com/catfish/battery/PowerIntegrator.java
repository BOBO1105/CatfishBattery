package com.catfish.battery;

/**
 * Pack energy from the power read once a second (owner, 2026-12-01). Ten-second samples of a pack power that swings
 * between -30 and +60 kW in a few seconds put a short trip's energy 15-45 % off (18:20-18:46: 1.36 kWh against
 * 1.56 / 1.86 from the BMS); one-second steps of the cached voltage x current (no I/O, the channels keep them fresh)
 * follow the drive closely. Trapezoids over steps up to MAX_STEP_MS; a longer gap (head unit asleep, data lost)
 * counts nothing. Energy out of the pack and back in are kept apart. Pure and thread-safe.
 *
 * On a plug-in hybrid the same steps are split by the engine (1.9.4): while it runs (at either end of a step, or
 * unknown) the wheels or the pack may take fuel energy, so that step's pack energy and distance (speed integrated
 * over the step) are also counted apart, and driving use rests on electric km only.
 */
final class PowerIntegrator {
    static final long MAX_STEP_MS = 5_000L;

    private long lastTs = Long.MIN_VALUE;
    private double lastKw = Double.NaN, lastKmh = Double.NaN;
    private boolean lastEngine;
    private double outWh, inWh, engineOutWh, engineInWh, km, engineKm;
    private long coveredMs;

    /** One reading: power in kW (+ out of the pack), or null / NaN when unknown. No engine, no distance. */
    synchronized void add(long ts, Double kw) { add(ts, kw, null, false); }

    /**
     * One reading: power in kW (+ out of the pack), speed in km/h (null / NaN when unknown) and whether the engine
     * runs or may run ({@code engine}: true when running or unknown on a car that has one).
     */
    synchronized void add(long ts, Double kw, Double kmh, boolean engine) {
        double now = kw == null ? Double.NaN : kw, speed = kmh == null ? Double.NaN : kmh;
        boolean step = ts > lastTs && ts - lastTs <= MAX_STEP_MS;
        boolean engineStep = engine || lastEngine;
        if (step && Double.isFinite(now) && Double.isFinite(lastKw)) {
            long dt = ts - lastTs;
            double wh = (lastKw + now) / 2d * dt / 3600d;
            if (wh > 0) outWh += wh; else inWh -= wh;
            if (engineStep) { if (wh > 0) engineOutWh += wh; else engineInWh -= wh; }
            coveredMs += dt;
        }
        if (step && Double.isFinite(speed) && Double.isFinite(lastKmh)) {
            double d = Math.max(0, (lastKmh + speed) / 2d) * (ts - lastTs) / 3_600_000d;
            km += d;
            if (engineStep) engineKm += d;
        }
        lastTs = ts;
        lastKw = now;
        lastKmh = speed;
        lastEngine = engine;
    }

    /** {out Wh, in Wh, covered ms} since this integrator started; monotonic, for deltas between readers' ticks. */
    synchronized double[] totals() { return new double[] { outWh, inWh, coveredMs }; }

    /** {engine out Wh, engine in Wh, km, engine km} since this integrator started; monotonic. */
    synchronized double[] engineTotals() { return new double[] { engineOutWh, engineInWh, km, engineKm }; }
}
