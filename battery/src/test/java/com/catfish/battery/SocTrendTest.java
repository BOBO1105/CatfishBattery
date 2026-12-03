package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** The HV PACK sparkline: its window follows the car's state, its axis never exaggerates a tiny change. */
public class SocTrendTest {
    private static final TimeZone BANGKOK = TimeZone.getTimeZone("Asia/Bangkok");
    private static final long MIN = 60_000L, HOUR = 60 * MIN;
    private static final long NOW = 1794708000000L + 8 * HOUR; // 2026-11-14 17:00 +07

    /** Points every 10 min over the last 24 h; soc(t) given by the caller. */
    private static JSONObject history(java.util.function.LongToDoubleFunction soc, JSONObject live) throws Exception {
        JSONArray points = new JSONArray();
        for (long t = NOW - 24 * HOUR; t <= NOW; t += 10 * MIN) {
            points.put(new JSONArray().put(t).put(soc.applyAsDouble(t)).put(0).put(30).put(3));
        }
        return new JSONObject().put("points", points).put("live", live == null ? JSONObject.NULL : live);
    }

    private static JSONObject data(Integer gear, long leftParkMs, double target) throws Exception {
        JSONObject flow = new JSONObject();
        if (Double.isFinite(target)) flow.put("targetSoc", target);
        JSONObject d = new JSONObject().put("streamConnected", true).put("leftParkMs", leftParkMs).put("flow", flow);
        if (gear != null) d.put("gear", gear);
        return d;
    }

    @Test public void chargingShowsThisChargeWithTheTarget() throws Exception {
        long start = NOW - 125 * MIN;                       // plugged 14:55
        JSONObject live = new JSONObject().put("start", start);
        SocTrend t = SocTrend.of(history(ts -> ts < start ? 61 : 61 + (ts - start) / (double) MIN * 0.176, live),
                data(4, 0, 100), NOW, BANGKOK);
        assertEquals("SOC · THIS CHARGE", t.label);
        assertEquals("plugged 14:55", t.fromText);
        assertEquals(start, t.fromMs);
        assertEquals(100, t.target, 0);
        assertEquals(100, t.hi, 0);                         // the target fits, the axis stops at 100 %
        assertTrue(t.delta.startsWith("+"));
        assertTrue(t.delta.endsWith(" · 2 h 5 min"));
    }

    @Test public void drivingShowsThisTripSinceLeavingPark() throws Exception {
        long left = NOW - 38 * MIN;                         // left P 16:22
        SocTrend t = SocTrend.of(history(ts -> ts < left ? 88.4 : 88.4 - (ts - left) / (double) MIN * 0.142, null),
                data(1, left, Double.NaN), NOW, BANGKOK);
        assertEquals("SOC · THIS TRIP", t.label);
        assertEquals("left P 16:22", t.fromText);
        assertTrue(t.delta.startsWith("\u2212"));
        assertTrue(t.delta.endsWith(" · 38 min"));
        assertTrue(Double.isNaN(t.target));
        for (double ts : t.ts) assertTrue(ts >= left);
    }

    @Test public void drivingWithAnUnknownStartFallsBackToTheLastHour() throws Exception {
        SocTrend t = SocTrend.of(history(ts -> 80, null), data(1, 0, Double.NaN), NOW, BANGKOK);
        assertEquals("SOC · 1 H", t.label);
        assertEquals(NOW - HOUR, t.fromMs);
    }

    @Test public void parkedOrUnknownGearShowsTheLastDay() throws Exception {
        assertEquals("SOC · 24 H", SocTrend.of(history(ts -> 83, null), data(4, 0, Double.NaN), NOW, BANGKOK).label);
        SocTrend unknown = SocTrend.of(history(ts -> 83, null), data(null, 0, Double.NaN), NOW, BANGKOK);
        assertEquals("SOC · 24 H", unknown.label);
        assertEquals("\u221224 h", unknown.fromText);
    }

    @Test public void windowIsAtLeastFifteenMinutes() throws Exception {
        SocTrend t = SocTrend.of(history(ts -> 80, null), data(1, NOW - 2 * MIN, Double.NaN), NOW, BANGKOK);
        assertEquals(NOW - 15 * MIN, t.fromMs);
    }

    @Test public void axisIsAtLeastFivePercentTallSoAFlatParkStaysFlat() throws Exception {
        SocTrend t = SocTrend.of(history(ts -> 83 + (NOW - ts) / (double) HOUR * 0.4 / 24, null),
                data(4, 0, Double.NaN), NOW, BANGKOK);
        assertTrue(t.hi - t.lo >= 5);
        assertTrue(t.lo <= 83 && t.hi >= 83.4);
        assertEquals("\u22120.4 %", t.delta);
    }

    @Test public void tooFewPointsIsEmptyNotFake() throws Exception {
        JSONObject h = new JSONObject().put("points", new JSONArray()
                .put(new JSONArray().put(NOW).put(80).put(0).put(30).put(3))).put("live", JSONObject.NULL);
        SocTrend t = SocTrend.of(h, data(4, 0, Double.NaN), NOW, BANGKOK);
        assertTrue(t.empty());
        assertEquals("", t.delta);
        assertFalse(SocTrend.of(history(ts -> 80, null), data(4, 0, Double.NaN), NOW, BANGKOK).empty());
    }

    @Test public void missingSocValuesAreSkipped() throws Exception {
        JSONArray points = new JSONArray()
                .put(new JSONArray().put(NOW - 30 * MIN).put(81).put(0).put(30).put(3))
                .put(new JSONArray().put(NOW - 20 * MIN).put(JSONObject.NULL).put(0).put(30).put(3))
                .put(new JSONArray().put(NOW - 10 * MIN).put(80).put(0).put(30).put(3));
        SocTrend t = SocTrend.of(new JSONObject().put("points", points), data(4, 0, Double.NaN), NOW, BANGKOK);
        assertEquals(2, t.soc.length);
    }

    @Test public void headerLayoutKeepsParkedSingleLineAndSplitsChargingDuration() throws Exception {
        // 24h parked: no duration, fits comfortably on one line aligned with the HV pack title
        SocTrend parked = SocTrend.of(history(ts -> 83, null), data(4, 0, Double.NaN), NOW, BANGKOK);
        assertEquals("+0.0 %", parked.change);
        assertEquals("", parked.duration);
        SocTrend.HeaderLayout single = SocTrend.HeaderLayout.compute(185, 398, 6, 52, parked, 72, 48, 48, 0);
        assertFalse(single.hasRow2);
        assertEquals("+0.0 %", single.row1Right);
        assertEquals(31f, single.row1Y, 0.01f);
        assertEquals(52f, single.plotTop, 0.01f);

        // Charging ("SOC · 本次充电" + "+10.6 % · 1 小时 5 分钟"): splits duration to row 2 so label and delta never overlap
        long start = NOW - 65 * MIN;
        JSONObject live = new JSONObject().put("start", start);
        SocTrend charging = SocTrend.of(history(ts -> ts <= NOW - 60 * MIN ? 38.6 : 38.6 + (ts - (NOW - 60 * MIN)) / (double) MIN * (10.6 / 60.0), live),
                data(4, 0, 100), NOW, BANGKOK);
        assertEquals("+10.6 %", charging.change);
        assertEquals("1 h 5 min", charging.duration);
        SocTrend.HeaderLayout split = SocTrend.HeaderLayout.compute(185, 398, 6, 52, charging, 122, 160, 52, 76);
        assertTrue(split.hasRow2);
        assertTrue(split.row2Muted);
        assertEquals("+10.6 %", split.row1Right);
        assertEquals("1 h 5 min", split.row2Right);
        assertTrue("row 1 gap", (398 - 52) - (185 + 122) >= SocTrend.HeaderLayout.MIN_GAP);
        assertTrue("row 2 below row 1", split.row2Y - split.row1Bottom >= 10f);
        assertTrue("plot below row 2", split.plotTop > split.row2Bottom);
        // 100 % target at plotTop is on the left while row 2 sits on the right -> stays neatly above dashed line
        assertEquals(split.plotTop - 4f, split.targetLabelY(split.plotTop, 185, 32), 0.01f);
    }

    @Test public void headerLayoutStacksAndScalesWhenRow1WouldCollide() throws Exception {
        long start = NOW - 775 * MIN; // 12 h 55 min
        JSONObject live = new JSONObject().put("start", start);
        SocTrend charging = SocTrend.of(history(ts -> ts < start ? 10 : 10 + (ts - start) / (double) MIN * (90.0 / 775.0), live),
                data(4, 0, 100), NOW, BANGKOK);
        // Narrow sparkline where even label + change cannot share row 1
        SocTrend.HeaderLayout stacked = SocTrend.HeaderLayout.compute(185, 320, 6, 52, charging, 110, 175, 58, 92);
        assertTrue(stacked.hasRow2);
        assertFalse(stacked.row2Muted);
        assertEquals("", stacked.row1Right);
        assertEquals(charging.delta, stacked.row2Right);
        assertTrue("scaled delta fits inside sparkline", stacked.row2RightSize < SocTrend.HeaderLayout.DELTA_SIZE);
        assertTrue("scaled delta stays at or above minimum readable size", stacked.row2RightSize >= SocTrend.HeaderLayout.MIN_TEXT_SIZE);
        // Stacked row 2 reaches across to the left -> target label at plotTop flips cleanly below the dashed line
        assertEquals(stacked.plotTop + 12f, stacked.targetLabelY(stacked.plotTop, 185, 32), 0.01f);
    }
}
