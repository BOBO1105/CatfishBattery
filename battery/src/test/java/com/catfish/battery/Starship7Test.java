package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** 2026 Galaxy Starship 7 EM-i (P145-A1-E04): a plug-in hybrid on the E245 data paths (1.9.6). */
public class Starship7Test {
    @Before @After public void clean() { VehicleProfile.reset(); I18n.setZh(false); }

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
        assertTrue(VehicleProfile.thermalPowerNotReported());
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
            assertFalse(m.name(), VehicleProfile.thermalPowerNotReported());
            assertFalse(m.name(), VehicleProfile.hidesUnavailableReadings());
            assertFalse(m.name(), VehicleProfile.readsE245HybridTelemetry());
        }
        // the BECM read stays where it was before (the EX5 family), off on the Galaxy E5
        assertTrue(VehicleProfile.becmSohReadable());
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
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
        // the car parked, 2026-12-02: 349.5 V x 0.6 A out, DC-DC 160 W, the generator and the traction motor idle
        return new JSONObject().put("streamConnected", true).put("battVoltageV", 349.5).put("battCurrentA", 0.6)
                .put("isgVoltageV", 351.5).put("isgCurrentA", 0.0).put("dcdcW", 160).put("rangeKm", 198)
                .put("rangeSource", "VHAL SENSOR_TYPE_ENDURANCE_MILEAGE_EV")
                .put("cells", new org.json.JSONArray())
                .put("flow", new JSONObject().put("whlMotV", 350.0).put("whlMotA", 0.0).put("whlMotW", 0.0).put("rangeMode", 1))
                .put("hybrid", new JSONObject().put("fuelRangeKm", 121).put("combinedRangeKm", 319).put("fuelPct", 10).put("engineRpm", 0));
    }

    @Test public void theStarship7sPagesShowTheElectricRangeAndLeaveOutItsDeadSignals() throws Exception {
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
        for (String gone : new String[] { "Cabin climate", "Battery thermal", "12 V battery SOC", "Rated-condition range", "Range at charge target" })
            assertFalse(gone, has(rows, gone));
        for (DataSheet.Row r : rows) assertFalse(r.item, UiFormat.MISSING.equals(r.value));

        SchematicData s = new SchematicData(live());
        assertFalse(s.loadShown[1]);
        assertFalse(s.loadShown[2]);
        assertTrue(s.loadShown[0] && s.loadShown[3]);
        assertTrue(s.showSoh);       // the SOH comes over CAN
        assertFalse(s.showLvSoc);    // its 12 V sensor sends 0 %
        assertEquals(319, s.combinedRangeKm, 0);

        // the Galaxy E5's loads card keeps its four rows
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        SchematicData e5 = new SchematicData(live());
        assertTrue(e5.loadShown[1] && e5.loadShown[2]);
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
