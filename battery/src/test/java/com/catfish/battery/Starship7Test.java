package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.catfish.battery.EvccApiProtocol.PropertyDescriptor;
import com.catfish.battery.EvccApiProtocol.PropertyRecord;
import com.catfish.battery.EvccApiProtocol.PropertySelector;
import com.catfish.battery.EvccApiProtocol.Source;
import com.catfish.battery.EvccApiProtocol.Status;
import com.catfish.battery.EvccApiProtocol.Value;
import com.catfish.battery.EvccApiProtocol.ValueType;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** 2026 Galaxy Starship 7 EM-i (P145-A1-E04): a plug-in hybrid on the E245 data paths (1.9.6). */
public class Starship7Test {
    @Before @After public void clean() {
        EvccApiChannel.resetForTest();
        VehicleProfile.reset();
        I18n.setZh(false);
    }

    @Test public void onlyTheCheckedBuildIsThe2026Starship7() {
        VehicleProfile.Identification car = VehicleProfile.identify("P145-A1-E04", "DHU650G", "512068");
        assertEquals(VehicleProfile.Model.STARSHIP_7, car.model);
        assertEquals("Build.MODEL", car.source);
        assertEquals(VehicleProfile.Model.STARSHIP_7, VehicleProfile.identify("p145-a1-e04", "", null).model);
        // Bare P145 is the separately checked 2025 car; unknown suffixes remain unmatched.
        assertEquals(VehicleProfile.Model.STARSHIP_7_2025, VehicleProfile.identify("P145", "", null).model);
        assertEquals(VehicleProfile.Model.GENERIC, VehicleProfile.identify("P145-A1-E05", "DHU650G", null).model);
        // the Galaxy E5 stays the Galaxy E5
        assertEquals(VehicleProfile.Model.GALAXY_E5, VehicleProfile.identify("E245", "antora1000_e245", "999722").model);
    }

    @Test public void theStarship7IsAHybridOnTheE245PathsAndNeverGetsTheBecmRequest() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7);
        assertTrue(VehicleProfile.usesE245Protocols());
        assertFalse(VehicleProfile.becmSohReadable());
        assertTrue(VehicleProfile.hasCombustionEngine());
        assertTrue(VehicleProfile.rangeRemainingIsCombined());
        assertTrue(VehicleProfile.zeroRangeIsUnreported());
        assertTrue(VehicleProfile.totDistanceInZcu2Frame3F());
        assertTrue(VehicleProfile.lvSocNotReported());
        assertTrue(VehicleProfile.usesEnergyDistributionThermalLoads());
        assertFalse(VehicleProfile.thermalPowerNotReported());
        assertTrue(VehicleProfile.hidesUnavailableReadings());
        assertTrue(VehicleProfile.readsE245HybridTelemetry());
        // it has cells, sensors and an SOH: the Cells view and the Health page stay
        assertTrue(VehicleProfile.showsCellsView());
        assertTrue(VehicleProfile.showsHealthPage());
        assertEquals("CNY", BatterySettings.defaultCurrency);

        for (VehicleProfile.Model m : new VehicleProfile.Model[] { VehicleProfile.Model.GALAXY_E5, VehicleProfile.Model.EX5 }) {
            VehicleProfile.setDetectedModel(m);
            assertFalse(m.name(), VehicleProfile.hasCombustionEngine());
            assertFalse(m.name(), VehicleProfile.rangeRemainingIsCombined());
            assertFalse(m.name(), VehicleProfile.zeroRangeIsUnreported());
            assertFalse(m.name(), VehicleProfile.totDistanceInZcu2Frame3F());
            assertFalse(m.name(), VehicleProfile.lvSocNotReported());
            assertFalse(m.name(), VehicleProfile.usesEnergyDistributionThermalLoads());
            assertFalse(m.name(), VehicleProfile.thermalPowerNotReported());
            assertFalse(m.name(), VehicleProfile.hidesUnavailableReadings());
            assertFalse(m.name(), VehicleProfile.readsE245HybridTelemetry());
        }
        // the BECM read stays enabled on the EX5 family and Galaxy E5 (now resolves geely_dxapp.apk), off on the Starship 7
        assertTrue(VehicleProfile.becmSohReadable());
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertTrue(VehicleProfile.becmSohReadable());
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7);
        assertFalse(VehicleProfile.becmSohReadable());
    }

    @Test public void aRangeOfZeroIsNotGivenOnTheStarship7() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7);
        assertTrue(Double.isNaN(CarSignals.givenRange(0)));
        assertEquals(153, CarSignals.givenRange(153), 0);
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertEquals(0, CarSignals.givenRange(0), 0);
    }

    private static byte[] motorola(CanSpiDecoder.Signal s, long raw) {
        byte[] frame = new byte[64];
        int bit = s.startBit;
        for (int i = s.length - 1; i >= 0; i--) {
            if (((raw >> i) & 1) != 0) frame[bit / 8] |= (byte) (1 << (bit % 8));
            bit = bit % 8 == 0 ? bit + 15 : bit - 1;
        }
        return frame;
    }

    @Test public void theOdometerComesFromTheStarship7sOwnFrameNever0x103() {
        List<CanSpiDecoder.Frame> frames = new ArrayList<>();
        // 0x103 on ZCU_CANFD2 is a head-unit settings frame on this car: bits that would read as 1234567.8 km
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_ZCU2, 0x103, motorola(CanSpiDecoder.ODOMETER_TOT, 12345678)));
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_ZCU2, 0x3F, motorola(CanSpiDecoder.ODOMETER_TOT_ZCU2_3F, 159419)));
        CanSpiDecoder.Snapshot snapshot = new CanSpiDecoder.Snapshot(0, frames);
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7);
        assertEquals(15941.9, PackEnergy.hiResOdometer(snapshot), 1e-9);
        // without 0x3F it falls back to BkpOfDstTrvldHiResl (0x3C0), still never 0x103
        frames.remove(1);
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_CONNECTIVITY, 0x3C0, motorola(CanSpiDecoder.ODOMETER_HIRES, 159419)));
        assertEquals(15941.9, PackEnergy.hiResOdometer(new CanSpiDecoder.Snapshot(0, frames)), 1e-9);
        // the Galaxy E5 keeps its own layout (0x103 first)
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertEquals(1234567.8, PackEnergy.hiResOdometer(new CanSpiDecoder.Snapshot(0, frames)), 1e-6);
    }

    private static JSONObject live() throws Exception {
        // the car parked with cabin Air PTC running (2026-12-03): 349.5 V x 2.7 A (~944 W), DC-DC 240 W, AcEgyDistbn 680 W, ThmEgyDistbn 0 W
        return new JSONObject().put("streamConnected", true).put("battVoltageV", 349.5).put("battCurrentA", 2.7)
                .put("isgVoltageV", 351.5).put("isgCurrentA", 0.0).put("dcdcW", 240)
                .put("cabinThermW", 680).put("battThermW", 0).put("rangeKm", 198)
                .put("rangeSource", "VHAL SENSOR_TYPE_ENDURANCE_MILEAGE_EV")
                .put("cells", new org.json.JSONArray())
                .put("flow", new JSONObject().put("whlMotV", 350.0).put("whlMotA", 0.0).put("whlMotW", 0.0).put("rangeMode", 1))
                .put("hybrid", new JSONObject().put("fuelRangeKm", 121).put("combinedRangeKm", 319).put("fuelPct", 10).put("engineRpm", 0));
    }

    @Test public void theStarship7sPagesShowTheElectricRangeAndThermalLoadsWhileLeavingOutDeadSignals() throws Exception {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7);
        List<DataSheet.Row> rows = DataSheet.rows(live(), true);
        DataSheet.Row range = find(rows, "Displayed electric range");
        assertEquals("198 km", range.value);
        assertEquals("VHAL SENSOR_TYPE_ENDURANCE_MILEAGE_EV", range.source);
        assertEquals("121 km", find(rows, "Fuel range").value);
        assertEquals("VHAL SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL", find(rows, "Fuel range").source);
        assertEquals("319 km", find(rows, "Combined range").value);
        assertEquals("10 %", find(rows, "Fuel level").value);
        assertEquals("APVP EngNSafeEngN", find(rows, "Engine speed").source);
        assertEquals("350.0 V · 0.0 A · 0 W", find(rows, "P3 traction motor").value);
        assertEquals("680 W", find(rows, "Cabin climate").value);
        assertEquals("AcEgyDistbn", find(rows, "Cabin climate").source);
        assertEquals("0 W", find(rows, "Battery thermal").value);
        assertEquals("ThmEgyDistbn", find(rows, "Battery thermal").source);
        for (String gone : new String[] { "12 V battery SOC", "Rated-condition range", "Range at charge target" })
            assertFalse(gone, has(rows, gone));
        for (DataSheet.Row r : rows) assertFalse(r.item, UiFormat.MISSING.equals(r.value));

        SchematicData s = new SchematicData(live());
        assertTrue(s.loadShown[0] && s.loadShown[1] && s.loadShown[2] && s.loadShown[3]);
        assertEquals("0 W", s.loadPower[0]);
        assertEquals("680 W", s.loadPower[1]);
        assertEquals("0 W", s.loadPower[2]);
        assertEquals("24 W", s.loadPower[3]); // 349.5 * 2.7 - 680 - 240 = 23.65 W -> 24 W (no longer ~700 W in Other)
        assertTrue(s.showSoh);       // the SOH comes over CAN
        assertFalse(s.showLvSoc);    // its 12 V sensor sends 0 %
        assertEquals(319, s.combinedRangeKm, 0);

        // the Galaxy E5 keeps its four rows and original provenance labels
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        SchematicData e5 = new SchematicData(live());
        assertTrue(e5.loadShown[1] && e5.loadShown[2]);
        List<DataSheet.Row> e5Rows = DataSheet.rows(live(), false);
        assertEquals("HvCabinThermPwrCns", find(e5Rows, "Cabin climate").source);
        assertEquals("HvBattThermPwrCns", find(e5Rows, "Battery thermal").source);
    }

    @Test public void starship7SubscribesAndDecodesAcEgyDistbnAndThmEgyDistbnWithoutDeadLegacySignals() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        List<PropertySelector> selectors = EvccApiChannel.buildSelectors(Collections.emptyList());
        assertTrue(selectors.contains(PropertySelector.byName("AcEgyDistbn")));
        assertTrue(selectors.contains(PropertySelector.byName("ThmEgyDistbn")));
        assertFalse(selectors.contains(PropertySelector.byName("HvCabinThermPwrCns")));
        assertFalse(selectors.contains(PropertySelector.byName("HvBattThermPwrCns")));

        long now = System.currentTimeMillis();
        EvccApiChannel.acceptRecord(evccRecord("AcEgyDistbn", Source.APVP, 680L, now), now);
        EvccApiChannel.acceptRecord(evccRecord("ThmEgyDistbn", Source.APVP, 0L, now), now);
        EvccApiChannel.acceptRecord(evccRecord("HvCabinThermPwrCns", Source.APVP, 0L, now), now);
        assertEquals(680.0, EvccApiChannel.scalar(VehicleBatteryReader.cabinThermalKey(), 0, VehicleBatteryReader.thermalMaxW()), 0);
        assertEquals(0.0, EvccApiChannel.scalar(VehicleBatteryReader.batteryThermalKey(), 0, VehicleBatteryReader.thermalMaxW()), 0);

        List<EvccApiChannel.PropertyRow> propRows = EvccApiChannel.statusSnapshot().properties;
        EvccApiChannel.PropertyRow cabinRow = propRows.stream().filter(r -> "Cabin climate".equals(r.label)).findFirst().orElse(null);
        EvccApiChannel.PropertyRow battRow = propRows.stream().filter(r -> "Battery thermal".equals(r.label)).findFirst().orElse(null);
        assertNotNull(cabinRow);
        assertNotNull(battRow);
        assertEquals("680 W", cabinRow.valueText);
        assertTrue(cabinRow.sourceDetail.contains("AcEgyDistbn"));
        assertEquals("0 W", battRow.valueText);
        assertTrue(battRow.sourceDetail.contains("ThmEgyDistbn"));

        // Raw 1023 = 20460 W sentinel is rejected and clears the cached value (even on descriptor-only callbacks).
        EvccApiChannel.acceptRecord(evccRecord(null, "AcEgyDistbn", Source.APVP, 20460L, now), now + 1);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.cabinThermalKey(), 0, VehicleBatteryReader.thermalMaxW()));

        // Native APVP resolves AcEgyDistbn / ThmEgyDistbn by name from the car's table and skips HvCabinThermPwrCns.
        Map<String, Integer> table = new HashMap<>();
        table.put("AcEgyDistbn", 306184778);
        table.put("ThmEgyDistbn", 306184896);
        table.put("HvCabinThermPwrCns", 306184675);
        table.put("HvBattThermPwrCns", 306184674);
        ApvpBatteryStream.Plan plan = ApvpBatteryStream.plan(table);
        String req = new String(ApvpBatteryStream.subscription(plan), StandardCharsets.ISO_8859_1);
        assertTrue(req.contains("AcEgyDistbn"));
        assertTrue(req.contains("ThmEgyDistbn"));
        assertFalse(req.contains("HvCabinThermPwrCns"));
        assertFalse(req.contains("HvBattThermPwrCns"));
        List<double[]> got = new ArrayList<>();
        ApvpBatteryStream.decodeSignal(apvpIntSignal(306184778, "AcEgyDistbn", 620), plan, apvpListener(got), null);
        assertEquals(1, got.size());
        assertEquals(VehicleBatteryReader.CABIN_EGY_DISTBN_W, (int) got.get(0)[0]);
        assertEquals(620.0, got.get(0)[1], 0);

        // Galaxy E5 never subscribes or reads AcEgyDistbn / ThmEgyDistbn.
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        List<PropertySelector> e5Selectors = EvccApiChannel.buildSelectors(Collections.emptyList());
        assertFalse(e5Selectors.contains(PropertySelector.byName("AcEgyDistbn")));
        assertFalse(e5Selectors.contains(PropertySelector.byName("ThmEgyDistbn")));
        assertTrue(e5Selectors.contains(PropertySelector.byName("HvCabinThermPwrCns")));
        assertNull(EvccApiChannel.reading(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 0, 20440));
        String e5Req = new String(ApvpBatteryStream.subscription(ApvpBatteryStream.plan(table)), StandardCharsets.ISO_8859_1);
        assertFalse(e5Req.contains("AcEgyDistbn"));
        assertTrue(e5Req.contains("HvCabinThermPwrCns"));
    }

    private static PropertyRecord evccRecord(String name, String source, long val, long now) {
        return evccRecord(PropertySelector.byName(name), name, source, val, now);
    }

    private static PropertyRecord evccRecord(PropertySelector sel, String name, String source, long val, long now) {
        PropertyDescriptor desc = new PropertyDescriptor(source, 0L, "", Collections.emptyList(), "", name,
                null, "", "", 0, "", "INT32", "R", "", Collections.emptyList(), null, 1L);
        Value value = new Value(ValueType.LONG, null, val, null, null, null, String.valueOf(val), true, Status.AVAILABLE, now);
        return new PropertyRecord("", sel, source, desc, value, Status.OK, "", Collections.emptyList());
    }

    private static byte[] apvpIntSignal(int id, String name, int value) {
        ByteArrayOutputStream ident = new ByteArrayOutputStream();
        varint(ident, 8); varint(ident, id); field(ident, 2, name.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream zigzag = new ByteArrayOutputStream();
        varint(zigzag, ((long) value << 1) ^ (value >> 31));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        field(out, 1, ident.toByteArray());
        field(out, 3, zigzag.toByteArray());
        return out.toByteArray();
    }

    private static void varint(ByteArrayOutputStream out, long value) {
        do { int b = (int) (value & 127); value >>>= 7; out.write(b | (value != 0 ? 128 : 0)); } while (value != 0);
    }

    private static void field(ByteArrayOutputStream out, int tag, byte[] value) {
        varint(out, tag * 8 + 2); varint(out, value.length); out.write(value, 0, value.length);
    }

    private static ApvpBatteryStream.Listener apvpListener(List<double[]> got) {
        return new ApvpBatteryStream.Listener() {
            @Override public void scalar(int id, double value) { got.add(new double[]{id, value}); }
            @Override public void cells(int[] payload) { }
            @Override public void cellTemps(int[] payload) { }
            @Override public void cellTemp(int sensor, int tempC) { }
            @Override public void connected(boolean connected) { }
        };
    }

    @Test public void theAuthorizationPromptIsForAuthorizationProblemsOnly() {
        assertTrue(EvccApiChannel.needsAuthorization(EvccApiChannel.State.UNAUTHORIZED));
        assertFalse(EvccApiChannel.needsAuthorization(EvccApiChannel.State.SERVICE_DISABLED));
        assertTrue(EvccApiChannel.needsAuthorization(EvccApiChannel.State.MISSING_PERMISSION));
        for (EvccApiChannel.State s : new EvccApiChannel.State[] { EvccApiChannel.State.CONNECTED, EvccApiChannel.State.BINDING,
                EvccApiChannel.State.NOT_INSTALLED, EvccApiChannel.State.DISCONNECTED, EvccApiChannel.State.WAITING_TO_RETRY,
                EvccApiChannel.State.DISABLED, EvccApiChannel.State.INCOMPATIBLE })
            assertFalse(s.name(), EvccApiChannel.needsAuthorization(s));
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
