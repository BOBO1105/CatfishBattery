package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

/** Typed paid amounts and charger kWh: the only high-confidence money and loss (owner, 2026-12-01). */
public class ChargeStatsTest {
    static final long WED = ChargingCostTest.WED_NOON;
    static final long DAY = 86400000L;

    /** A charge of {@code kwh} into the pack; paid / meter null = not typed. */
    static JSONObject charge(long start, String type, double kwh, Double paid, Double meter) throws Exception {
        return new JSONObject("{\"start\":" + start + ",\"end\":" + (start + 3600000L) + ",\"socStart\":40,\"socEnd\":80,"
                + "\"kwhIn\":" + kwh + ",\"kwhAdded\":" + kwh + ",\"type\":\"" + type + "\",\"parked\":false,\"charger\":null,"
                + "\"paid\":" + (paid == null ? "null" : paid) + ",\"meterKwh\":" + (meter == null ? "null" : meter) + "}");
    }

    @Test
    public void theLossNeedsATypedChargerKwhThatFitsTheCar() throws Exception {
        assertEquals(10, ChargeStats.loss(charge(WED, "ac", 18, null, 20.0)), 1e-9); // 1 - 18 / 20
        assertNull(ChargeStats.loss(charge(WED, "ac", 18, 30.0, null)));             // only a price: no loss
        assertNull(ChargeStats.loss(charge(WED, "ac", 18, null, null)));             // nothing typed: none, never a guess
        assertNull(ChargeStats.loss(charge(WED, "ac", 18, null, 12.0)));             // the pack took more than the charger gave
        assertTrue(ChargeStats.meterOdd(charge(WED, "ac", 18, null, 12.0)));
        assertNull(ChargeStats.loss(charge(WED, "dc", 10, null, 20.0)));             // 50 % gone: not this charge's kWh
        assertFalse(ChargeStats.entered(charge(WED, "dc", 10, null, null)));
        assertTrue(ChargeStats.entered(charge(WED, "dc", 10, 0.0, null)));           // a free charge is typed too
    }

    @Test
    public void averagesKeepAcAndDcApartAndCountOnlyWhatWasTyped() throws Exception {
        List<JSONObject> list = ChargeStats.list(new JSONArray()
                .put(charge(WED, "ac", 18, 12.0, 20.0))
                .put(charge(WED + DAY, "ac", 27, null, 30.0))
                .put(charge(WED + 2 * DAY, "dc", 38, 60.0, 40.0))
                .put(charge(WED + 3 * DAY, "dc", 30, null, null)));
        ChargeStats.Loss ac = ChargeStats.averageLoss(list, "ac"), dc = ChargeStats.averageLoss(list, "dc");
        assertEquals(10, ac.pct, 1e-9); // 1 - (18 + 27) / (20 + 30)
        assertEquals(2, ac.charges);
        assertEquals(5, dc.pct, 1e-9);  // the untyped DC charge counts nowhere
        assertEquals(1, dc.charges);
        ChargeStats.Price p = ChargeStats.averagePrice(list);
        assertEquals(72 / 60.0, p.perMeterKwh, 1e-9); // (12 + 60) / (20 + 40)
        assertEquals(72 / 56.0, p.perPackKwh, 1e-9);  // (12 + 60) / (18 + 38)
        assertEquals(2, p.paidCharges);
        assertNull(ChargeStats.averageLoss(ChargeStats.list(new JSONArray().put(charge(WED, "ac", 18, 30.0, null))), "ac"));
    }

    @Test
    public void historyShowsALossTileOnlyOnceChargerKwhWereTyped() throws Exception {
        JSONObject none = new JSONObject().put("sessions", new JSONArray().put(charge(WED - DAY, "ac", 18, null, null))).put("live", JSONObject.NULL);
        List<HistoryModel.Kpi> k = new HistoryModel(none, ChargingCostTest.cost(), WED, ChargingCostTest.BKK).kpis();
        assertEquals(3, k.size()); // no charging-loss tile at all
        assertTrue(k.get(1).estimate);
        assertTrue(k.get(1).value.startsWith("\u2248 "));

        JSONObject typed = new JSONObject().put("sessions", new JSONArray().put(charge(WED - DAY, "ac", 18, 12.0, 20.0))).put("live", JSONObject.NULL);
        HistoryModel m = new HistoryModel(typed, ChargingCostTest.cost(), WED, ChargingCostTest.BKK);
        k = m.kpis();
        assertEquals(4, k.size());
        assertEquals("AC 10.0 %", k.get(3).value);
        assertFalse(k.get(1).estimate); // the average price is the typed one
        assertEquals("\u0e3f0.6", k.get(1).value);
        HistoryModel.Row r = m.months().get(0).rows.get(0);
        assertTrue(r.paid && r.entered);
        assertEquals("\u0e3f12.0", r.cost); // the amount paid, not an estimate
        assertEquals("20.00 kWh", r.meter);
    }

    @Test
    public void entriesKeepTheirTrailTheLastRowWinsAndEmptyRemoves() throws Exception {
        File f = File.createTempFile("entries", ".csv");
        try {
            Files.write(f.toPath(), (ChargeEntries.HEADER + "\n"
                    + ChargeEntries.row(1000, 1, 30, 20) + "\n"
                    + ChargeEntries.row(2000, 2, Double.NaN, 15) + "\n"
                    + ChargeEntries.row(1000, 3, 32.5, 20) + "\n"
                    + ChargeEntries.row(2000, 4, Double.NaN, Double.NaN) + "\n"
                    + "junk,row\n").getBytes(StandardCharsets.UTF_8));
            Map<Long, ChargeEntries.Entry> e = ChargeEntries.read(f);
            assertEquals(1, e.size());
            assertEquals(32.5, e.get(1000L).paid, 1e-9);
            assertEquals(3, e.get(1000L).savedAt);
        } finally {
            f.delete();
        }
        assertFalse(ChargeEntries.valid(Double.NaN, Double.NaN));
        assertFalse(ChargeEntries.valid(-1, 20));
        assertFalse(ChargeEntries.valid(10, 0));
        assertTrue(ChargeEntries.valid(0, Double.NaN));
    }
}
