package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.TimeZone;

/** Prices and costs shared by the Charging and History pages (the WebView's commonScript money / chargeCost). */
public class ChargingCostTest {
    static final TimeZone BKK = TimeZone.getTimeZone("Asia/Bangkok");
    // Wed 18 Nov 2026 12:00 +07 (on-peak) and Sat 21 Nov 2026 12:00 +07 (weekend, off-peak)
    static final long WED_NOON = 1794978000000L;
    static final long SAT_NOON = WED_NOON + 3 * 86400000L;

    static JSONObject settings() throws Exception {
        return new JSONObject("{\"currency\":\"THB\",\"chargers\":["
                + "{\"id\":\"home\",\"name\":\"Home\",\"price\":4,\"tou\":true,\"peak\":6,\"offPeak\":2.5},"
                + "{\"id\":\"volta\",\"name\":\"PEA VOLTA\",\"price\":7.5,\"tou\":false,\"peak\":0,\"offPeak\":0}],"
                + "\"ac\":\"home\",\"dc\":\"volta\",\"lossAc\":10,\"lossDc\":5,\"budget\":1500,\"alertSoc\":0}");
    }

    static ChargingCost cost() throws Exception { return new ChargingCost(settings(), BKK); }

    @Test
    public void moneyHasOneDecimalUnderAHundredThenGroupedWholeNumbers() throws Exception {
        ChargingCost c = cost();
        assertEquals("฿12.3", c.money(12.34));
        assertEquals("฿1,235", c.money(1234.6));
        assertEquals("--", c.money(null));
        assertEquals("--", c.money(Double.NaN));
    }

    @Test
    public void currencySymbolFollowsSettingsAndDefaultsToBaht() throws Exception {
        assertEquals("$", new ChargingCost(new JSONObject("{\"currency\":\"USD\",\"chargers\":[]}"), BKK).symbol());
        assertEquals("฿", new ChargingCost(null, BKK).symbol());
        assertEquals("4.50 ฿/kWh", cost().rateText(4.5));
    }

    @Test
    public void chargerIsThePickElseTheDefaultForTheKind() throws Exception {
        ChargingCost c = cost();
        assertEquals("home", c.chargerOf(new JSONObject("{\"type\":\"ac\"}")).getString("id"));
        assertEquals("volta", c.chargerOf(new JSONObject("{\"type\":\"dc\"}")).getString("id"));
        assertEquals("volta", c.chargerOf(new JSONObject("{\"type\":\"ac\",\"charger\":\"volta\"}")).getString("id"));
        assertEquals("home", c.chargerOf(new JSONObject("{\"type\":null,\"charger\":null}")).getString("id"));
        assertEquals("home", c.chargerOf(new JSONObject("{\"charger\":\"gone\"}")).getString("id"));
        assertNull(new ChargingCost(null, BKK).chargerOf(new JSONObject("{}")));
    }

    @Test
    public void touRateIsOnPeakOnWeekdayDaytimeOnly() throws Exception {
        ChargingCost c = cost();
        JSONObject home = c.chargerOf(new JSONObject("{}"));
        assertEquals(6, c.rateOf(home, session(WED_NOON, false)), 0);
        assertEquals(2.5, c.rateOf(home, session(SAT_NOON, false)), 0);
        assertEquals(2.5, c.rateOf(home, session(WED_NOON - 4 * 3600000L, false)), 0); // 08:00
        assertEquals(2.5, c.rateOf(home, session(WED_NOON, true)), 0); // parked: time unknown
    }

    @Test
    public void chargeCostAddsTheLossOfItsKind() throws Exception {
        ChargingCost c = cost();
        JSONObject dc = new JSONObject("{\"type\":\"dc\",\"start\":" + WED_NOON + ",\"end\":" + WED_NOON + "}");
        assertEquals(10 / 0.95 * 7.5, c.chargeCost(dc, 10.0), 1e-9);
        assertEquals(9 / 0.9 * 6, c.chargeCost(session(WED_NOON, false), 9.0), 1e-9);
        assertNull(c.chargeCost(dc, null));
        assertNull(new ChargingCost(null, BKK).chargeCost(dc, 10.0));
    }

    @Test
    public void drivingIsPricedAtTheAcChargerOffPeak() throws Exception {
        ChargingCost c = cost();
        assertEquals(2.5, c.homeRate(), 0);
        assertEquals(9 / 0.9 * 2.5, c.driveCost(9.0), 1e-9);
        assertNull(c.driveCost(null));
    }

    @Test
    public void energyOfAChargeIsThePowerSumElseThePackFigure() throws Exception {
        // watched while it ran: the pack power added up (the warm pack moves the BMS's available energy)
        assertEquals(11, ChargingCost.kwhOf(new JSONObject("{\"kwhAdded\":12.5,\"kwhIn\":11}")), 0);
        // slept through: what the car showed on waking
        assertEquals(12.5, ChargingCost.kwhOf(new JSONObject("{\"kwhAdded\":12.5,\"kwhIn\":0,\"parked\":true}")), 0);
        assertEquals(12.5, ChargingCost.kwhOf(new JSONObject("{\"kwhAdded\":12.5,\"kwhIn\":11,\"parked\":true}")), 0);
        assertEquals(11, ChargingCost.kwhOf(new JSONObject("{\"kwhAdded\":null,\"kwhIn\":11}")), 0);
        assertNull(ChargingCost.kwhOf(new JSONObject("{\"kwhAdded\":null,\"kwhIn\":null}")));
    }

    @Test
    public void touFollowsTheChargersHoursAndSplitsAChargeByTime() throws Exception {
        java.util.TimeZone sh = java.util.TimeZone.getTimeZone("Asia/Shanghai");
        JSONObject settings = new JSONObject(BatterySettings.clean("{\"currency\":\"CNY\",\"chargers\":[{\"id\":\"home\",\"name\":\"家充\","
                + "\"tou\":true,\"peak\":0.61,\"offPeak\":0.31}]}"));
        JSONObject home = settings.getJSONArray("chargers").getJSONObject(0);
        assertEquals(23, home.getInt("offStart")); // CNY default valley 23:00-07:00, weekends not special
        assertEquals(7, home.getInt("offEnd"));
        ChargingCost c = new ChargingCost(settings, sh);
        long wed2200 = 1795960800000L; // Wed 2 Dec 2026 22:00 in Shanghai
        // 22:00-02:00: one hour on-peak, three off-peak -> 0.25 x 0.61 + 0.75 x 0.31
        JSONObject night = new JSONObject("{\"type\":\"ac\",\"start\":" + wed2200 + ",\"end\":" + (wed2200 + 4 * 3600000L) + ",\"parked\":false}");
        assertEquals(0.25 * 0.61 + 0.75 * 0.31, c.rateOf(home, night), 1e-9);
        // a Saturday noon charge is on-peak under the CNY default (no weekend valley)
        long satNoon = wed2200 + 2 * 86400000L + 14 * 3600000L;
        assertTrue(!c.offPeakAt(satNoon, home));
        assertTrue(c.offPeakAt(wed2200 + 3 * 3600000L, home)); // 01:00
    }

    static JSONObject session(long mid, boolean parked) throws Exception {
        return new JSONObject("{\"type\":\"ac\",\"start\":" + mid + ",\"end\":" + mid + ",\"parked\":" + parked + "}");
    }
}
