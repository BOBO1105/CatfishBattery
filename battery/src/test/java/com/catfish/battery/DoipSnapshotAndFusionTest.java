package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Pure-JVM tests for DoIP read-only DID decoding, JSON persistence, open-time Park refresh,
 * 6 precision fusions, and backward-compatible UI/DataSheet rendering on supported vs unsupported cars.
 */
public class DoipSnapshotAndFusionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @After public void clean() {
        VehicleProfile.reset();
        PackEnergy.setLatest(null);
        I18n.setZh(false);
    }

    private static byte[] hex(String s) {
        String clean = s.replaceAll("\\s+", "");
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static byte[] reply(int did, String dataHex) {
        byte[] data = hex(dataHex);
        byte[] out = new byte[3 + data.length];
        out[0] = 0x62;
        out[1] = (byte) ((did >> 8) & 0xFF);
        out[2] = (byte) (did & 0xFF);
        System.arraycopy(data, 0, out, 3, data.length);
        return out;
    }

    private static DoipSnapshot sampleE245Snapshot(long ts) {
        DoipSnapshot.Builder b = new DoipSnapshot.Builder(ts);

        // BECM (0x1635): verified wire formats from E245 DoIP captures
        b.acceptReply(UdsPolicy.BECM, 0x496D, reply(0x496D, "00002542")); // 9538 / 100 = 95.38 %
        b.acceptReply(UdsPolicy.BECM, 0x4803, reply(0x4803, "9444"));     // 37956 / 100 = 379.56 V
        b.acceptReply(UdsPolicy.BECM, 0x497C, reply(0x497C, "9453"));     // 37971 / 100 = 379.71 V
        b.acceptReply(UdsPolicy.BECM, 0x4A23, reply(0x4A23, "68F2"));     // 26866 Wh
        b.acceptReply(UdsPolicy.BECM, 0x49F6, reply(0x49F6, "03B0"));     // 944 * 20 = 18880 Wh
        b.acceptReply(UdsPolicy.BECM, 0x495E, reply(0x495E, "0365C0A0")); // 57,000,096 / 1e6 = 57.000096 %
        b.acceptReply(UdsPolicy.BECM, 0x495F, reply(0x495F, "035C9940")); // 56,400,192 / 1e6 = 56.400192 %
        b.acceptReply(UdsPolicy.BECM, 0x4960, reply(0x4960, "03612CF0")); // 56,700,144 / 1e6 = 56.700144 %
        b.acceptReply(UdsPolicy.BECM, 0x489C, reply(0x489C, "00018A88")); // 101000 / 1000 = 101.00 kW
        b.acceptReply(UdsPolicy.BECM, 0x489E, reply(0x489E, "0002D2A8")); // 185000 / 1000 = 185.00 kW
        b.acceptReply(UdsPolicy.BECM, 0x4947, reply(0x4947, "3700"));     // 14080 / 100 = 140.80 Ah
        b.acceptReply(UdsPolicy.BECM, 0xEE02, reply(0xEE02, "36EC"));     // 14060 / 100 = 140.60 Ah
        b.acceptReply(UdsPolicy.BECM, 0x4804, reply(0x4804, "42"));       // 66 - 50 = 16.0 °C
        b.acceptReply(UdsPolicy.BECM, 0xF430, reply(0xF430, "C9"));       // 201 warm-up cycles
        // Geely BCD+ASCII part number: 8892820438 + " B "
        b.acceptReply(UdsPolicy.BECM, 0xF1AA, reply(0xF1AA, "8892820438204220"));

        // 4B2B: 12 active cells (3300..3311 mV) + trailing 0x0000 unused slots
        b.acceptReply(UdsPolicy.BECM, 0x4B2B, reply(0x4B2B,
                "0CE40CE50CE60CE70CE80CE90CEA0CEB0CEC0CED0CEE0CEF00000000"));
        // 4B2C: 3 active sensors at u16/100 - 50 °C -> 16.12 (6612=19D4), 16.45 (6645=19F5), 16.28 (6628=19E4) + 0x0000
        b.acceptReply(UdsPolicy.BECM, 0x4B2C, reply(0x4B2C, "19D419F519E40000"));
        // 4B2D: 12 active status slots (11 x 0x3002, 1 x 0x3003) + trailing 0x0000
        b.acceptReply(UdsPolicy.BECM, 0x4B2D, reply(0x4B2D,
                "30023002300330023002300230023002300230023002300200000000"));

        // CDD (0x1650): LV 13.7 V, 33.4 A, HV in 499 W, DCDC PCB 18 °C, OBC 20 °C, AC inlets 19/18 °C, CC 10000 Ohm, OBC avail 6600 W
        b.acceptReply(UdsPolicy.CDD, 0xEE04, reply(0xEE04, "89"));       // 13.7 V
        b.acceptReply(UdsPolicy.CDD, 0xEE06, reply(0xEE06, "014E"));     // 33.4 A
        b.acceptReply(UdsPolicy.CDD, 0xEE09, reply(0xEE09, "01F3"));     // 499 W
        b.acceptReply(UdsPolicy.CDD, 0xEE07, reply(0xEE07, "3A"));       // 58 - 40 = 18 °C
        b.acceptReply(UdsPolicy.CDD, 0xEE1F, reply(0xEE1F, "3C"));       // 60 - 40 = 20 °C
        b.acceptReply(UdsPolicy.CDD, 0xEE22, reply(0xEE22, "3B3A"));     // 19 °C, 18 °C
        b.acceptReply(UdsPolicy.CDD, 0xEE12, reply(0xEE12, "2710"));     // 10000 Ohm
        b.acceptReply(UdsPolicy.CDD, 0xEE1C, reply(0xEE1C, "19C8"));     // 6600 W

        // ZCUDM (0x1D01): verified E245 formulas
        b.acceptReply(UdsPolicy.ZCUDM, 0x4025, reply(0x4025, "021B"));   // 539 - 511 = 28.0 mA
        b.acceptReply(UdsPolicy.ZCUDM, 0x4090, reply(0x4090, "8061"));   // 32865 / 64 - 512 = 1.515625 A
        b.acceptReply(UdsPolicy.ZCUDM, 0x4029, reply(0x4029, "0122"));   // 290 * 0.5 - 128 = 17.0 °C
        b.acceptReply(UdsPolicy.ZCUDM, 0x4027, reply(0x4027, "018F"));   // 399 days
        b.acceptReply(UdsPolicy.ZCUDM, 0x40CC, reply(0x40CC, "2D"));     // 45 Ah
        b.acceptReply(UdsPolicy.ZCUDM, 0x40B0, reply(0x40B0, "64"));     // 1.00 Cn
        b.acceptReply(UdsPolicy.ZCUDM, 0x40CE, reply(0x40CE, "010A"));   // 266 * 0.05 = 13.30 Cn
        b.acceptReply(UdsPolicy.ZCUDM, 0x4026, reply(0x4026, "0050"));   // 80 * 0.05 = 4.00 Cn
        b.acceptReply(UdsPolicy.ZCUDM, 0x40CF, reply(0x40CF, "0009"));   // 9 * 0.05 = 0.45 Cn
        b.acceptReply(UdsPolicy.ZCUDM, 0x40D0, reply(0x40D0, "022D"));   // 557 / 64 = 8.703125 Cn
        // 4262: two 10-byte transition records [next, prev, pad3, ts_u32le, pad1]
        b.acceptReply(UdsPolicy.ZCUDM, 0x4262, reply(0x4262,
                "06010000000100000000" + "0A030000000200000000"));

        // XCU (0x1612) & BCM (0x1D81): verified E245 formulas
        b.acceptReply(UdsPolicy.XCU, 0xEE1F, reply(0xEE1F, "02F6"));     // 758 * 0.1 - 60 = 15.8 °C
        b.acceptReply(UdsPolicy.XCU, 0x4990, reply(0x4990, "42"));       // 66 - 50 = 16 °C
        b.acceptReply(UdsPolicy.XCU, 0x4A34, reply(0x4A34, "00000256")); // 598 * 0.1 - 40 = 19.8 °C
        b.acceptReply(UdsPolicy.XCU, 0xEE46, reply(0xEE46, "19F6"));     // 6646 / 100 - 50 = 16.46 °C
        b.acceptReply(UdsPolicy.BCM, 0xDD05, reply(0xDD05, "035C"));     // 860 * 0.1 - 70 = 16.0 °C

        return b.build();
    }

    @Test public void decodesAllVerifiedDoipDidsAndRoundTripsJsonAndDisk() throws Exception {
        long ts = 1_770_000_000_000L;
        DoipSnapshot snap = sampleE245Snapshot(ts);
        assertTrue(snap.hasAny());
        assertTrue(snap.hasDeepHealthMetrics());
        assertEquals(95.38, snap.sohPct, 0.001);
        assertEquals(379.56, snap.packVoltageV, 0.001);
        assertEquals(379.71, snap.cellVoltageSumV, 0.001);
        assertEquals(26866.0, snap.energyLeftWh, 0.001);
        assertEquals(18880.0, snap.energyRoomWh, 0.001);
        assertEquals(57.00, snap.cellSocMaxPct, 0.001);
        assertEquals(56.40, snap.cellSocMinPct, 0.001);
        assertEquals(56.70, snap.cellSocAvgPct, 0.001);
        assertEquals(0.60, snap.cellSocSpreadPct(), 0.001);
        assertEquals(101.00, snap.chargeLimitKw, 0.001);
        assertEquals(185.00, snap.dischargeLimitKw, 0.001);
        assertEquals(140.80, snap.estCapacityAh, 0.001);
        assertEquals(140.60, snap.estCapacity2Ah, 0.001);
        assertEquals(16.0, snap.battCoolantInC, 0.001);
        assertEquals(201, snap.warmUpCycles);
        assertEquals("8892820438 B", snap.becmSwPart);
        assertEquals(12, snap.cellVoltagesMv.length);
        assertEquals(3311, snap.cellVoltagesMv[11]);
        assertEquals(3, snap.packTempsC.length);
        assertEquals(16.45, snap.packTempsC[1], 0.001);
        assertEquals(12, snap.cellStateSlots);
        assertEquals(1, snap.cellStateNonDefault);
        assertEquals(0x3002, snap.cellStateModalRaw);
        assertEquals(499.0, snap.dcdcHvPowerW, 0.001);
        assertEquals(18.0, snap.dcdcPcbTempC, 0.001);
        assertEquals(20.0, snap.obcTempC, 0.001);
        assertEquals(19.0, snap.acInletTemp1C, 0.001);
        assertEquals(18.0, snap.acInletTemp2C, 0.001);
        assertEquals(10000.0, snap.acCcResistanceOhm, 0.001);
        assertEquals(6600.0, snap.obcAvailPowerW, 0.001);
        assertEquals(28.0, snap.lvQuiescentMa, 0.001);
        assertEquals(1.515625, snap.lvCurrentA, 0.001);
        assertEquals(17.0, snap.lvTempC, 0.001);
        assertEquals(399, snap.lvServiceDays);
        assertEquals(45.0, snap.lvCapacityAh, 0.001);
        assertEquals(13.30, snap.lvChargeCycles, 0.001);
        assertEquals("01\u219206, 03\u21920A", snap.modeTransitionSummary);
        assertEquals(15.8, snap.hvCoolantTempHiResC, 0.001);
        assertEquals(16.0, snap.hvCoolantOutletC, 0.001);
        assertEquals(19.8, snap.edriveCoolantC, 0.001);
        assertEquals(16.46, snap.hvCoolingExtC, 0.001);
        assertEquals(16.0, snap.ambientTempC, 0.001);

        // Save to file & reload
        File file = new File(temp.getRoot(), "doip-latest.json");
        snap.save(file);
        DoipSnapshot loaded = DoipSnapshot.load(file);
        assertNotNull(loaded);
        assertEquals(snap.sohPct, loaded.sohPct, 0.001);
        assertEquals(snap.packVoltageV, loaded.packVoltageV, 0.001);
        assertEquals(snap.dcdcHvPowerW, loaded.dcdcHvPowerW, 0.001);
        assertEquals(snap.lvServiceDays, loaded.lvServiceDays);
        assertEquals(snap.modeTransitionSummary, loaded.modeTransitionSummary);
        assertEquals(snap.cellVoltagesMv.length, loaded.cellVoltagesMv.length);
        assertEquals(snap.packTempsC[1], loaded.packTempsC[1], 0.001);
    }

    @Test public void fusionUpgradesSixMetricsWhileFreshInParkAndFallsBackWhenDrivingOrStale() throws Exception {
        long ts = 1_770_000_000_000L;
        DoipSnapshot snap = sampleE245Snapshot(ts);

        JSONObject base = new JSONObject()
                .put("streamConnected", true)
                .put("battVoltageV", 379.5)
                .put("battCurrentA", 1.3)
                .put("lvBatteryV", 13.7)
                .put("dcdcHiA", 1.3)
                .put("dcdcLoA", 33.4)
                .put("dcdcW", 458)
                .put("dcdcOn", true)
                .put("energyWh", 26800)
                .put("bms", new JSONObject().put("leftWh", 26800).put("roomWh", 18800).put("sohPct", 95.5).put("ageMs", 1000))
                .put("vehicle", new JSONObject().put("kwh", 49.56).put("seenCells", 12))
                .put("telemetrySources", new JSONObject().put("battVoltageV", "APVP HvBattUDc"))
                .put("cells", new JSONArray().put(new JSONObject().put("cell", 1).put("millivolts", 3299)))
                .put("cellTemps", new JSONArray().put(new JSONObject().put("sensor", 1).put("tempC", 16)));

        // 1. Fresh & parked -> all 6 precision upgrades active
        JSONObject fused = new JSONObject(base.toString());
        DoipFusion.apply(fused, snap, ts + 10_000L, true);
        assertEquals(95.38, fused.getJSONObject("soh").getDouble("pct"), 0.001);
        assertEquals(SohRecorder.BECM, fused.getJSONObject("soh").getString("source"));
        assertEquals(379.56, fused.getDouble("battVoltageV"), 0.001);
        assertEquals("DoIP BECM 4803", fused.getJSONObject("telemetrySources").getString("battVoltageV"));
        assertEquals(26866.0, fused.getDouble("energyWh"), 0.001);
        assertEquals(18880.0, fused.getJSONObject("bms").getDouble("roomWh"), 0.001);
        assertEquals(12, fused.getJSONArray("cells").length());
        assertEquals(3, fused.getJSONArray("cellTemps").length());
        assertEquals(16.45, fused.getJSONArray("cellTemps").getJSONObject(1).getDouble("tempC"), 0.001);
        assertEquals(499.0, fused.getDouble("dcdcHvPowerDoipW"), 0.001);

        // Schematic uses 499 W exact CDD HV input power -> 92 % efficiency, 0.01 V powerLine, uniform 0.1 C sensors, 12V health tag
        SchematicData sch = new SchematicData(fused);
        assertTrue(sch.packVA.startsWith("379.56 V"));
        assertTrue(sch.powerLine.startsWith("379.56 V"));
        assertEquals("499 W", sch.dcInPower);
        assertEquals("DoIP CDD \u00b7 499 W", sch.dcInVA);
        assertEquals("92 % efficient", sch.dcEfficiency);
        assertEquals("16.5°", sch.sensorReadings[1]);
        assertEquals("Temp", sch.lvHealthHead);
        assertEquals("17.0 \u00b0C", sch.lvHealthMain);
        assertEquals("In service 399 d", sch.lvHealthSub);

        // Idle low-current draw (0.4 A = 152 W) with valid motor/thermal/DCDC shows 0 W instead of "--"
        JSONObject idle = new JSONObject(fused.toString())
                .put("battCurrentA", 0.4).put("isgVoltageV", 379.5).put("isgCurrentA", 0.0)
                .put("cabinThermW", 0).put("battThermW", 0);
        assertEquals("0 W", new SchematicData(idle).loadPower[3]);

        // CellsModel exact temps preserve 0.01 C; StatusFacts renders 0.1 C, 0.01 % SOH, SOC diff, coolant/ambient, and 0.01 kWh remaining
        Map<Integer, Double> exact = CellsModel.sensorTempsExact(fused);
        assertEquals(16.45, exact.get(2), 0.001);
        StatusFacts facts = StatusFacts.from(fused);
        assertEquals("16.5 \u00b0C", facts.tempMax);
        assertEquals("16.1 \u00b0C", facts.tempMin);
        assertEquals("0.3 \u00b0C", facts.tempSpread);
        assertEquals("12 cells", facts.cellDeltaNote);
        assertEquals("3 sensors", facts.tempSpreadNote);
        assertEquals("0.60 %", facts.cellSocDiff);
        assertEquals("56.4\u201357.0 %", facts.cellSocDiffNote);
        assertEquals("Ambient", facts.tempEnvTitle);
        assertEquals("16.0 \u00b0C", facts.tempEnv);
        assertEquals("Coolant 15.8 °C", facts.tempEnvNote);
        assertEquals("26.87 kWh", facts.remaining);
        assertTrue(facts.usableNote.contains("95.38 %"));

        // DataSheet shows high-precision SOH, 0.01 V pack voltage, cell voltage sum, EE09 DCDC, and all DoIP groups
        List<DataSheet.Row> rows = DataSheet.rows(fused, true);
        assertEquals("95.38 %", find(rows, "State of health").value);
        assertEquals("379.56 V", find(rows, "Pack voltage").value);
        assertEquals("379.71 V", find(rows, "Cell voltage sum").value);
        assertEquals("499 W", find(rows, "HV side power").value);
        assertEquals("0.60 %", find(rows, "Cell SOC spread").value);
        assertEquals("140.80 Ah / 140.60 Ah", find(rows, "Estimated capacity (aged)").value);
        assertEquals("17.0 \u00b0C", find(rows, "12 V battery temperature").value);
        assertEquals("399 days", find(rows, "12 V days in service").value);
        assertEquals("28 mA", find(rows, "12 V quiescent current").value);
        assertTrue(find(rows, "HV battery coolant temp").value.startsWith("15.8 \u00b0C"));
        assertEquals("16.0 \u00b0C", find(rows, "Exterior ambient temperature").value);
        assertEquals("8892820438 B", find(rows, "BECM software part").value);

        // Verify Chinese labels render cleanly when ZH is enabled
        I18n.setZh(true);
        List<DataSheet.Row> zhRows = DataSheet.rows(fused, true);
        assertEquals("95.38 %", find(zhRows, "健康度 SOH").value);
        assertEquals("0.60 %", find(zhRows, "电芯 SOC 极差").value);
        assertEquals("399 天", find(zhRows, "12 V 蓄电池服役天数").value);
        I18n.setZh(false);

        // 2. Driving (not parked) -> live dynamic readings stay from live CAN/APVP, while static SOH & doip card remain
        JSONObject driving = new JSONObject(base.toString());
        DoipFusion.apply(driving, snap, ts + 10_000L, false);
        assertEquals(95.38, driving.getJSONObject("soh").getDouble("pct"), 0.001);
        assertEquals(379.5, driving.getDouble("battVoltageV"), 0.001);
        assertEquals(26800.0, driving.getDouble("energyWh"), 0.001);
        assertFalse(driving.has("dcdcHvPowerDoipW"));

        // 3. Stale (> 180s in Park) -> falls back to live telemetry for dynamic fields
        JSONObject stale = new JSONObject(base.toString());
        DoipFusion.apply(stale, snap, ts + DoipSnapshot.LIVE_FUSION_MAX_AGE_MS + 1_000L, true);
        assertEquals(379.5, stale.getDouble("battVoltageV"), 0.001);
        assertFalse(stale.has("dcdcHvPowerDoipW"));
    }

    @Test public void unsupportedVehicleWithNoDoipKeepsOriginalRowsAndFormattingUnchanged() throws Exception {
        JSONObject base = new JSONObject()
                .put("streamConnected", true)
                .put("battVoltageV", 379.5)
                .put("battCurrentA", 2.0)
                .put("lvBatteryV", 13.6)
                .put("dcdcHiA", 1.3)
                .put("dcdcLoA", 29.8)
                .put("dcdcOn", true)
                .put("bms", new JSONObject().put("leftWh", 20000).put("roomWh", 23000).put("sohPct", 95.5).put("ageMs", 1000))
                .put("vehicle", new JSONObject().put("kwh", 49.56).put("seenCells", 1))
                .put("cells", new JSONArray().put(new JSONObject().put("cell", 1).put("millivolts", 3300)))
                .put("cellTemps", new JSONArray().put(new JSONObject().put("sensor", 1).put("tempC", 16)));

        DoipFusion.apply(base, null, 1_770_000_000_000L, true);
        assertFalse(base.has("doip"));
        assertFalse(base.has("dcdcHvPowerDoipW"));

        List<DataSheet.Row> rows = DataSheet.rows(base, false);
        assertEquals("95.5 %", find(rows, "State of health").value);
        assertEquals("379.5 V", find(rows, "Pack voltage").value);
        assertFalse(has(rows, "Cell voltage sum"));
        assertFalse(has(rows, "Cell SOC spread"));
        assertFalse(has(rows, "12 V days in service"));
        assertFalse(has(rows, "HV coolant temp (high-res)"));
        assertFalse(has(rows, "BECM software part"));

        StatusFacts facts = StatusFacts.from(base);
        assertEquals("16 \u00b0C", facts.tempMax);
        assertEquals("1 cell", facts.cellDeltaNote);
        assertEquals("1 sensor", facts.tempSpreadNote);
        assertEquals("", facts.cellSocDiff);
        assertEquals("", facts.tempEnv);
        assertTrue(facts.usableNote.contains("95.5 %"));
        SchematicData plain = new SchematicData(base);
        assertEquals("", plain.lvHealthMain);
        assertTrue(plain.powerLine.startsWith("379.5 V"));
        assertEquals("16°", plain.sensorReadings[0]);
    }

    @Test public void openTimeDoipCheckupRunsInParkWithDebounceAndLogsSohOncePerDayOrChange() {
        AtomicInteger gear = new AtomicInteger(SohRecorder.GEAR_PARK);
        SohRecorder rec = new SohRecorder(temp.getRoot(), gear::get, () -> Double.NaN);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<DoipSnapshot> saved = new AtomicReference<>();

        long t0 = 1_770_000_000_000L;
        // Not in Park -> skipped, does not consume debounce
        gear.set(8); // Drive
        rec.doipTick(t0, () -> { calls.incrementAndGet(); return sampleE245Snapshot(t0); }, saved::set, false);
        assertEquals(0, calls.get());
        assertNull(saved.get());

        // Shift to Park -> runs immediately on open
        gear.set(SohRecorder.GEAR_PARK);
        rec.doipTick(t0 + 1_000L, () -> { calls.incrementAndGet(); return sampleE245Snapshot(t0 + 1_000L); }, saved::set, false);
        assertEquals(1, calls.get());
        assertNotNull(saved.get());
        assertEquals(1, rec.entries().size());
        assertEquals(95.38, rec.entries().get(0).pct, 0.001);

        // Reopen within 60 s -> debounced (no bus spam)
        rec.doipTick(t0 + 20_000L, () -> { calls.incrementAndGet(); return sampleE245Snapshot(t0 + 20_000L); }, saved::set, false);
        assertEquals(1, calls.get());

        // Reopen after 65 s -> refreshes low-frequency DoIP snapshot, but does NOT duplicate identical same-day SOH row
        rec.doipTick(t0 + 66_000L, () -> { calls.incrementAndGet(); return sampleE245Snapshot(t0 + 66_000L); }, saved::set, false);
        assertEquals(2, calls.get());
        assertEquals(t0 + 66_000L, saved.get().timestampMs);
        assertEquals(1, rec.entries().size());
    }

    @Test public void mismatchedSingleMetricIsFilteredWhileValidMetricsStillFuse() throws Exception {
        long ts = 1_770_000_000_000L;
        DoipSnapshot snap = sampleE245Snapshot(ts); // packVoltage=379.56 V, temps ~16.3 C, energy=26866 Wh

        // Simulate a vehicle where live verified temp is 32 °C (so DoIP 4B2C 16.3 °C disagrees by > 8 °C),
        // while voltage, SOH, energy, cells, and DCDC all agree cleanly.
        JSONObject data = new JSONObject()
                .put("streamConnected", true)
                .put("battVoltageV", 379.5)
                .put("battCurrentA", 1.3)
                .put("lvBatteryV", 13.7)
                .put("dcdcHiA", 1.3)
                .put("dcdcLoA", 33.4)
                .put("dcdcOn", true)
                .put("energyWh", 26800)
                .put("battTempAvgC", 32.0)
                .put("bms", new JSONObject().put("leftWh", 26800).put("roomWh", 18800).put("sohPct", 95.5))
                .put("cellTemps", new JSONArray().put(new JSONObject().put("sensor", 1).put("tempC", 32)));

        DoipFusion.Validation check = DoipFusion.apply(data, snap, ts + 5_000L, true);
        assertNotNull(check);
        assertFalse(check.protocolMismatch);
        assertFalse(check.tempsOk);
        assertTrue(check.voltageOk);
        assertTrue(check.sohOk);
        assertEquals(1, check.mismatchCount);
        // Live verified 32 °C temperature is preserved (NOT overwritten by mismatched DoIP temp)
        assertEquals(32.0, data.getDouble("battTempAvgC"), 0.001);
        assertEquals(32, data.getJSONArray("cellTemps").getJSONObject(0).getInt("tempC"));
        // Matching metrics still upgraded cleanly
        assertEquals(379.56, data.getDouble("battVoltageV"), 0.001);
        assertEquals(95.38, data.getJSONObject("soh").getDouble("pct"), 0.001);
    }

    @Test public void multiMetricProtocolMismatchAutoFiltersEntireSnapshotToProtectVerifiedChannels() throws Exception {
        long ts = 1_770_000_000_000L;
        DoipSnapshot snap = sampleE245Snapshot(ts); // 379.56 V, ~16.3 C, 26866 Wh

        // Simulate a completely different vehicle platform (e.g. 800 V pack, 42 °C, 65 kWh) whose live EVCC/APVP data is healthy
        JSONObject otherCar = new JSONObject()
                .put("streamConnected", true)
                .put("battVoltageV", 685.2)
                .put("battCurrentA", 1.5)
                .put("energyWh", 65000)
                .put("battTempAvgC", 42.0)
                .put("bms", new JSONObject().put("leftWh", 65000).put("sohPct", 99.0))
                .put("cellTemps", new JSONArray().put(new JSONObject().put("sensor", 1).put("tempC", 42)));

        DoipFusion.Validation check = DoipFusion.apply(otherCar, snap, ts + 5_000L, true);
        assertNotNull(check);
        assertTrue(check.protocolMismatch);
        assertTrue(check.mismatchCount >= 2);
        // Entire DoIP snapshot is auto-filtered: zero mutations to otherCar
        assertFalse(otherCar.has("doip"));
        assertEquals(685.2, otherCar.getDouble("battVoltageV"), 0.001);
        assertEquals(65000.0, otherCar.getDouble("energyWh"), 0.001);
        assertEquals(42.0, otherCar.getDouble("battTempAvgC"), 0.001);
        assertFalse(otherCar.has("dcdcHvPowerDoipW"));
    }

    @Test public void unsupportedVehicleEntersAutoFallbackBackoffAndManualSwitchRestoresOriginalChannels() {
        AtomicInteger gear = new AtomicInteger(SohRecorder.GEAR_PARK);
        SohRecorder rec = new SohRecorder(temp.getRoot(), gear::get, () -> Double.NaN);
        AtomicInteger attempts = new AtomicInteger();
        long t0 = 1_770_000_000_000L;

        // First probe fails with missing OEM APK -> marks fallback and backs off for 30 min
        rec.doipTick(t0, () -> {
            attempts.incrementAndGet();
            throw new java.io.IOException("OEM DoIP diagnostic APK not present on this vehicle");
        }, snap -> { }, false);
        assertEquals(1, attempts.get());
        assertEquals("fallback", rec.doipStatus());

        // Auto open 5 minutes later -> skipped due to 30-min auto-fallback backoff
        rec.doipTick(t0 + 5 * 60_000L, () -> { attempts.incrementAndGet(); return sampleE245Snapshot(t0); }, snap -> { }, false);
        assertEquals(1, attempts.get());

        // Manual toggle off immediately disables DoIP channel cleanly
        BatteryDataHub.setDoipEnabled(null, false);
        assertFalse(BatteryDataHub.isDoipEnabled());
        assertNull(BatteryDataHub.latestDoip());
        BatteryDataHub.setDoipEnabled(null, true);
        assertTrue(BatteryDataHub.isDoipEnabled());
    }

    @Test public void fetchSnapshotSkipsRetainedDuplicateAndReturnsNewerLivePublish() throws Exception {
        try (java.net.ServerSocket server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread broker = new Thread(() -> {
                try (java.net.Socket s = server.accept()) {
                    java.io.InputStream in = s.getInputStream();
                    java.io.OutputStream out = s.getOutputStream();
                    in.read(new byte[256]); // CONNECT + SUBSCRIBE
                    out.write(mqttPublish("canspi", canspiPacket(1_770_000_001_000L))); // retained duplicate
                    out.flush();
                    Thread.sleep(80);
                    out.write(mqttPublish("canspi", canspiPacket(1_770_000_002_500L))); // fresh live publish
                    out.flush();
                } catch (Exception ignored) { }
            });
            broker.start();
            CanSpiDecoder.Snapshot got = SohRecorder.fetchSnapshot(port, 1500, SohRecorder.CONNECT_ENERGY, 1_770_000_001_000L);
            broker.join(1000);
            assertNotNull(got);
            assertEquals(1_770_000_002_500L, got.timestampMs);
        }
    }

    @Test public void estimatedRemainingAndRealRangeOmitApproxPrefix() throws Exception {
        JSONObject est = new JSONObject()
                .put("streamConnected", true)
                .put("energyEstWh", 18200)
                .put("vehicle", new JSONObject().put("kwh", 49.56).put("usableWh", 42200))
                .put("energyUse", new JSONObject().put("whPerKm", 177.0).put("km", 100))
                .put("cells", new JSONArray())
                .put("cellTemps", new JSONArray());
        StatusFacts f = StatusFacts.from(est);
        assertEquals("18.2 kWh", f.remaining);
        assertTrue(f.remainingNote.contains("estimate"));
        SchematicData sch = new SchematicData(est);
        assertEquals("18.2 kWh", sch.energyLeft);
        assertEquals("103", sch.rangeValues[SchematicData.RANGE_REAL_VIEW]);
    }

    private static byte[] canspiPacket(long ts) {
        byte[] b = new byte[10];
        for (int i = 0; i < 8; i++) b[i] = (byte) (ts >>> ((7 - i) * 8));
        return b;
    }

    private static byte[] mqttPublish(String topic, byte[] payload) {
        byte[] tb = topic.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int rem = 2 + tb.length + payload.length;
        byte[] out = new byte[2 + rem];
        out[0] = 0x30; // PUBLISH QoS 0
        out[1] = (byte) rem;
        out[2] = (byte) ((tb.length >> 8) & 0xFF);
        out[3] = (byte) (tb.length & 0xFF);
        System.arraycopy(tb, 0, out, 4, tb.length);
        System.arraycopy(payload, 0, out, 4 + tb.length, payload.length);
        return out;
    }

    private static boolean has(List<DataSheet.Row> rows, String item) {
        for (DataSheet.Row r : rows) if (r.item.equals(item)) return true;
        return false;
    }

    private static DataSheet.Row find(List<DataSheet.Row> rows, String item) {
        for (DataSheet.Row r : rows) if (r.item.equals(item)) return r;
        throw new AssertionError("no row " + item);
    }
}
