package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OdometerRefinerTest {
    /** One-second readings at a steady speed from {@code t} for {@code seconds}, the counter at {@code whole}. */
    private static long drive(OdometerRefiner r, long t, int seconds, double kmh, double whole) {
        for (int i = 0; i < seconds; i++) r.update(t += 1000, kmh, whole);
        return t;
    }

    @Test public void theTenthCountsFromTheCountersStepAndNeverPassesIt() {
        OdometerRefiner r = new OdometerRefiner();
        long t = drive(r, 0, 10, 36, 73247);
        assertFalse(r.anchored());
        assertEquals(73247, r.refined(73247), 1e-9);     // started mid-km: the tenth is not known, whole km only
        t = drive(r, t, 1, 36, 73248);                   // the car counts the next km, seen live
        assertTrue(r.anchored());
        assertEquals(73248.0, r.refined(73248), 1e-9);
        t = drive(r, t, 30, 36, 73248);                  // 0.3 km on
        assertEquals(73248.3, r.refined(73248), 0.011);
        drive(r, t, 200, 36, 73248);                     // the car has not counted the next km yet: held below it
        assertEquals(73248 + OdometerRefiner.CAP, r.refined(73248), 1e-9);
        // another whole value than the one tracked is returned as it is
        assertEquals(73250, r.refined(73250), 1e-9);
        assertTrue(Double.isNaN(r.refined(Double.NaN)));
    }

    @Test public void aStepAcrossAGapOrBackwardsLeavesTheTenthUnknown() {
        OdometerRefiner r = new OdometerRefiner();
        long t = drive(r, 0, 2, 0, 100);
        t = drive(r, t, 1, 0, 101);
        assertTrue(r.anchored());
        // asleep for an hour; driven meanwhile
        r.update(t + 3_600_000L, 0, 104);
        assertFalse(r.anchored());
        assertEquals(104, r.refined(104), 1e-9);
        // a counter going back is a reset, not a step
        r.update(t + 3_601_000L, 0, 103);
        assertFalse(r.anchored());
        assertEquals(103, r.refined(103), 1e-9);
    }

    @Test public void theStateSurvivesARestartWhileTheCounterStays() {
        OdometerRefiner r = new OdometerRefiner();
        long t = drive(r, 0, 2, 36, 500);
        t = drive(r, t, 1, 36, 501);
        drive(r, t, 45, 36, 501);
        String saved = r.state();
        OdometerRefiner after = new OdometerRefiner();
        after.restore(saved);
        after.update(10_000_000L, 0, 501);
        assertTrue(after.anchored());
        assertEquals(501.45, after.refined(501), 0.011);
        // the car moved on while the app was off: the saved tenth no longer applies
        OdometerRefiner moved = new OdometerRefiner();
        moved.restore(saved);
        moved.update(10_000_000L, 0, 503);
        assertFalse(moved.anchored());
        assertEquals(503, moved.refined(503), 1e-9);
        // nonsense is ignored
        OdometerRefiner bad = new OdometerRefiner();
        bad.restore("x,y,1");
        assertEquals("", bad.state());
    }

    @Test public void aTripReadsTenthsOnceTheCounterHasStepped() {
        OdometerRefiner r = new OdometerRefiner();
        long t = drive(r, 0, 5, 0, 1000);
        t = drive(r, t, 1, 0, 1001);                      // parked right after a step: anchored at 1001.0
        double start = r.refined(1001);
        t = drive(r, t, 49, 72, 1001);                    // 0.98 km at 72 km/h, shown up to the cap
        assertEquals(1001.9, r.refined(1001), 1e-9);
        t = drive(r, t, 1, 72, 1002);                     // the car counts the km
        t = drive(r, t, 30, 72, 1002);                    // 0.6 km more
        double end = r.refined(1002);
        assertEquals(1002.6, end, 0.001);
        assertEquals(1.6, end - start, 0.001);
    }
}
