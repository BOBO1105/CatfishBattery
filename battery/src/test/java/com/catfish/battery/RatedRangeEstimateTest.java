package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RatedRangeEstimateTest {
    private static final long DAY = 86_400_000L, NOW = 1_000 * DAY;

    @Test public void aLineThroughTheReadingsIsReadAt100() {
        RatedRangeEstimate e = new RatedRangeEstimate();
        // the car's figure need not reach 0 km at 0 %: 4.3 km per point plus 10 km gives 440 at 100 %
        for (int soc = 30; soc <= 70; soc += 2) e.observe(soc, Math.round(4.3 * soc + 10), NOW);
        assertEquals(440, e.km(NOW));
        assertEquals(430, e.kmPer100Soc(NOW), 1);
    }

    @Test public void nothingWithoutEnoughSpread() {
        RatedRangeEstimate e = new RatedRangeEstimate();
        for (int soc = 50; soc <= 60; soc++) e.observe(soc, 4.4 * soc, NOW); // 10 SOC points < 20
        assertEquals(0, e.km(NOW));
        assertTrue(Double.isNaN(e.kmPer100Soc(NOW)));
        e.observe(5, 22, NOW); // under SOC_MIN: the figure bends towards the reserve, never used
        assertEquals(0, e.km(NOW));
        e.observe(71, 312, NOW);
        assertEquals(440, e.km(NOW), 2);
    }

    @Test public void newReadingsReplaceOldOnesAndOldOnesAge() {
        RatedRangeEstimate e = new RatedRangeEstimate();
        for (int soc = 30; soc <= 60; soc += 5) e.observe(soc, 4.4 * soc, NOW - 90 * DAY);
        assertEquals(0, e.km(NOW)); // all older than 60 days
        for (int soc = 30; soc <= 60; soc += 5) assertTrue(e.observe(soc, 4.2 * soc, NOW)); // the pack has aged
        assertEquals(420, e.km(NOW));
        assertTrue(!e.observe(60, 252, NOW)); // the same reading changes nothing
    }

    @Test public void pointsSurviveARestart() {
        RatedRangeEstimate e = new RatedRangeEstimate();
        for (int soc = 30; soc <= 60; soc += 5) e.observe(soc, 4.4 * soc, NOW);
        RatedRangeEstimate again = new RatedRangeEstimate();
        again.load(e.save());
        assertEquals(e.km(NOW), again.km(NOW));
        again.load("x;1:2;50:abc:1;200:300:1");
        assertEquals(0, again.km(NOW));
    }
}
