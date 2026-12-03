package com.catfish.battery;

import static org.junit.Assert.assertArrayEquals;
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

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.util.Base64;
import java.util.Collections;
import java.util.List;

/** Unit tests for Geome Xingyuan (E22H) EVCC Open API CAPI signal decoding and end-to-end rendering. */
public class E22hCapiSignalsTest {

    @After
    public void tearDown() {
        EvccApiChannel.resetForTest();
        VehicleProfile.reset();
        CarSignals.carGear = null;
        I18n.setZh(false);
    }

    private static Value val(String type, Double d, Long l, Boolean b, String raw, String str) {
        return new Value(type, raw, l, d, b, str, str == null ? "" : str, true, Status.AVAILABLE, 1_000L);
    }

    private static PropertyRecord capiRec(int propId, int areaId, String name, String dataType, Value v) {
        PropertyDescriptor desc = new PropertyDescriptor(Source.CAPI, propId & 0xFFFF_FFFFL, Integer.toString(propId),
                Collections.emptyList(), "0x" + Integer.toHexString(propId), name,
                null, "", "", areaId, "", dataType, "R", "", Collections.emptyList(), null, 1L);
        PropertySelector sel = new PropertySelector(propId & 0xFFFF_FFFFL, "", Source.CAPI, areaId, null);
        return new PropertyRecord("", sel, Source.CAPI, desc, v, Status.OK, "", Collections.emptyList());
    }

    @Test
    public void parsesBytePayloadsAcrossAllWireFormats() {
        // 4902 = 0x1326 -> little-endian [0x26, 0x13] = [38, 19] -> -9.8 A
        int[] expected = new int[] { 0x26, 0x13 };
        String b64 = Base64.getEncoder().encodeToString(new byte[] { 0x26, 0x13 });
        assertArrayEquals(expected, E22hCapiSignals.parseBytes(val(ValueType.BYTES_BASE64, null, null, null, b64, b64), 2, "Bytes"));
        assertArrayEquals(expected, E22hCapiSignals.parseBytes(val(ValueType.STRING, null, null, null, "base64:" + b64, "base64:" + b64), 2, "Bytes"));
        assertArrayEquals(expected, E22hCapiSignals.parseBytes(val(ValueType.STRING, null, null, null, "[38, 19]", "[38, 19]"), 2, "Bytes"));
        assertArrayEquals(expected, E22hCapiSignals.parseBytes(val(ValueType.STRING, null, null, null, "38, 19", "38, 19"), 2, "Bytes"));
        assertArrayEquals(expected, E22hCapiSignals.parseBytes(val(ValueType.STRING, null, null, null, "26 13", "26 13"), 2, "Bytes"));
        assertArrayEquals(expected, E22hCapiSignals.parseBytes(val(ValueType.STRING, null, null, null, "0x26 0x13", "0x26 0x13"), 2, "Bytes"));
        assertArrayEquals(expected, E22hCapiSignals.parseBytes(val(ValueType.STRING, null, null, null, "26:13", "26:13"), 2, "Bytes"));
        assertArrayEquals(expected, E22hCapiSignals.parseBytes(val(ValueType.STRING, null, null, null, "2613", "2613"), 2, "Bytes"));

        // Signed Java byte[] string: [-98, 19] -> unsigned [0x9E, 0x13] = 5022 -> +2.2 A
        assertEquals(5022, E22hCapiSignals.parseUnsignedLe(val(ValueType.STRING, null, null, null, "[-98, 19]", "[-98, 19]"), 2, "Bytes"));
        // Plain decimal / annotated scalar fallback
        assertEquals(4902, E22hCapiSignals.parseUnsignedLe(val(ValueType.LONG, null, 4902L, null, "4902", "4902"), 2, ""));
        assertEquals(34, E22hCapiSignals.parseUnsignedLe(val(ValueType.STRING, null, null, null, "34 (0x22)", "34 (0x22)"), 1, ""));
    }

    @Test
    public void decodesAuditedE22hTelemetryAndRejectsSentinels() {
        E22hCapiSignals.Spec curr = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_BATT_CURR);
        assertEquals(-9.8, E22hCapiSignals.decodeScalar(curr, val(ValueType.STRING, null, null, null, "[38, 19]", "[38, 19]"), "Bytes"), 1e-6);
        assertEquals(2.2, E22hCapiSignals.decodeScalar(curr, val(ValueType.STRING, null, null, null, "[-98, 19]", "[-98, 19]"), "Bytes"), 1e-6);
        // Sentinel 0x3FFF -> NaN
        assertTrue(Double.isNaN(E22hCapiSignals.decodeScalar(curr, val(ValueType.STRING, null, null, null, "ff 3f", "ff 3f"), "Bytes")));

        E22hCapiSignals.Spec soc = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_SOC);
        assertEquals(79.3, E22hCapiSignals.decodeScalar(soc, val(ValueType.DOUBLE, 79.3, null, null, "79.3", "79.3"), "Float"), 1e-6);
        E22hCapiSignals.Spec socRaw = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_SOC_RAW);
        assertEquals(79.3, E22hCapiSignals.decodeScalar(socRaw, val(ValueType.STRING, null, null, null, "19 03", "19 03"), "Bytes"), 1e-6);

        E22hCapiSignals.Spec lv = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_LV_VOLT);
        assertEquals(14.1, E22hCapiSignals.decodeScalar(lv, val(ValueType.STRING, null, null, null, "[141, 0]", "[141, 0]"), "Bytes"), 1e-6);

        E22hCapiSignals.Spec obcV = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_OBC_VOLT);
        assertEquals(223.7, E22hCapiSignals.decodeScalar(obcV, val(ValueType.STRING, null, null, null, "bd 08", "bd 08"), "Bytes"), 1e-6);
        E22hCapiSignals.Spec obcA = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_OBC_CURR);
        assertEquals(15.3, E22hCapiSignals.decodeScalar(obcA, val(ValueType.STRING, null, null, null, "99 00", "99 00"), "Bytes"), 1e-6);

        E22hCapiSignals.Spec acKw = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_AC_CHARGE_KW);
        // Live EVCC single-byte JSON decimal array "[33]" must decode as decimal 33 -> 3.3 kW (never hex 0x33 -> 5.1 kW)
        assertEquals(3.3, E22hCapiSignals.decodeScalar(acKw, val(ValueType.STRING, null, null, null, "[33]", "[33]"), "Bytes"), 1e-6);
        assertEquals(3.4, E22hCapiSignals.decodeScalar(acKw, val(ValueType.STRING, null, null, null, "22", "22"), "Bytes"), 1e-6);
        assertTrue(Double.isNaN(E22hCapiSignals.decodeScalar(acKw, val(ValueType.STRING, null, null, null, "ff", "ff"), "Bytes")));

        E22hCapiSignals.Spec eta = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_AC_ETA);
        assertEquals(119.0, E22hCapiSignals.decodeScalar(eta, val(ValueType.STRING, null, null, null, "77 00", "77 00"), "Bytes"), 1e-6);
        assertTrue(Double.isNaN(E22hCapiSignals.decodeScalar(eta, val(ValueType.STRING, null, null, null, "ff 07", "ff 07"), "Bytes")));

        E22hCapiSignals.Spec dcKw = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_DC_CHARGE_KW);
        assertEquals(35.0, E22hCapiSignals.decodeScalar(dcKw, val(ValueType.STRING, null, null, null, "46 00", "46 00"), "Bytes"), 1e-6);

        // Range mode: 0/false -> RANGE_RATED(1), 1/true -> RANGE_DYNAMIC(2)
        E22hCapiSignals.Spec rm = E22hCapiSignals.byPropId(E22hCapiSignals.PROP_RANGE_MODE);
        assertEquals(VehicleProfile.RANGE_RATED, E22hCapiSignals.decodeScalar(rm, val(ValueType.LONG, null, 0L, null, "0", "0"), "Integer"), 0);
        assertEquals(VehicleProfile.RANGE_DYNAMIC, E22hCapiSignals.decodeScalar(rm, val(ValueType.LONG, null, 1L, null, "1", "1"), "Integer"), 0);
        assertEquals(VehicleProfile.RANGE_DYNAMIC, E22hCapiSignals.decodeScalar(rm, val(ValueType.BOOLEAN, null, null, true, "true", "true"), "Boolean"), 0);

        // Energy display 7-byte payload observed live: f8 07 00 01 65 03 00
        // u16le(f8,07)=2040 -> 0.0 kW drive; b2=0 -> 0 W climate; b3=1 -> 100 W other
        E22hCapiSignals.EnergyDisplay disp = E22hCapiSignals.decodeEnergyDisplay(
                val(ValueType.STRING, null, null, null, "f8070001650300", "f8070001650300"), "Bytes");
        assertNotNull(disp);
        assertEquals(0.0, disp.driveW, 1e-6);
        assertEquals(0.0, disp.climateW, 1e-6);
        assertEquals(100.0, disp.otherW, 1e-6);

        // Plug state helper
        assertEquals(1.0, E22hCapiSignals.acHandle(1.0, 2.0, 0.0), 0);
        assertEquals(0.0, E22hCapiSignals.dcHandle(1.0, 2.0, 0.0), 0);
        assertEquals(1.0, E22hCapiSignals.dcHandle(0.0, 0.0, 2.0), 0);
        assertEquals(0.0, E22hCapiSignals.acHandle(0.0, 0.0, 2.0), 0);
        assertNull(E22hCapiSignals.acHandle(null, null, null));
        assertNull(E22hCapiSignals.dcHandle(null, null, null));
        assertTrue(E22hCapiSignals.v2lPlugged(2.0));
        assertFalse(E22hCapiSignals.v2lPlugged(0.0));
    }

    @Test
    public void endToEndCapiTelemetryFeedsSignalsSchematicDataSheetAndDiagnostics() throws Exception {
        VehicleProfile.applyIdentity(VehicleProfile.identify("E22H", "IHU801G", null));
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        long now = System.currentTimeMillis();

        int B = E22hCapiSignals.AREA_ECARX_BYTES;
        // Feed live-audited stationary AC charging telemetry via EVCC CAPI:
        // CarService-converted scalars on areaId=0; raw byte[] vendor properties on ECARX zone 0x08000000.
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_SOC, 0, "INFO_ID_BMSH_BATTSOC", "Float",
                val(ValueType.DOUBLE, 79.3, null, null, "79.3", "79.3")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_BATT_VOLT, 0, "INFO_ID_BMSH_BATTVOLT", "Float",
                val(ValueType.DOUBLE, 303.0, null, null, "303.0", "303.0")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_BATT_CURR, B, "INFO_ID_BMSH_BATTCURR", "Bytes",
                val(ValueType.STRING, null, null, null, "[38, 19]", "[38, 19]")), now);
        // Stale areaId=0 cache for byte[] current must be ignored and must not overwrite live zone 0x08000000 reading
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_BATT_CURR, 0, "INFO_ID_BMSH_BATTCURR", "Bytes",
                val(ValueType.STRING, null, null, null, "[162, 19]", "[162, 19]")), now + 10);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_BATT_TEMP_AVG, 0, "INFO_ID_BMSH_BATTTEMPAVG", "Float",
                val(ValueType.DOUBLE, 23.0, null, null, "23.0", "23.0")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_RANGE, 0, "RANGE_REMAINING", "Float",
                val(ValueType.DOUBLE, 315.0, null, null, "315.0", "315.0")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_RANGE_MODE, 0, "RANGE_MODE", "Integer",
                val(ValueType.LONG, null, 0L, null, "0", "0")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_ODOMETER, 0, "PERF_ODOMETER", "Float",
                val(ValueType.DOUBLE, 12345.6, null, null, "12345.6", "12345.6")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_SPEED, 0, "PERF_VEHICLE_SPEED", "Float",
                val(ValueType.DOUBLE, 0.0, null, null, "0.0", "0.0")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_GEAR, 0, "CURRENT_GEAR", "Integer",
                val(ValueType.LONG, null, 4L, null, "4", "4")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_LV_VOLT, B, "VEH_LV_VOLT", "Bytes",
                val(ValueType.STRING, null, null, null, "8d 00", "8d 00")), now);
        // Quiet state byte[] property (DC-DC) works via areaId=0 fallback when zone 0x08000000 has not fired yet
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_DCDC_ACTIVE, 0, "DCDC_STATE", "Bytes",
                val(ValueType.STRING, null, null, null, "[1]", "[1]")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_OBC_VOLT, B, "OBC_UINACT", "Bytes",
                val(ValueType.STRING, null, null, null, "bd 08", "bd 08")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_OBC_CURR, B, "OBC_IINACT", "Bytes",
                val(ValueType.STRING, null, null, null, "99 00", "99 00")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_AC_CHARGE_KW, B, "CHRGDISCHRGPWRACT", "Bytes",
                val(ValueType.STRING, null, null, null, "22", "22")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_AC_ETA, B, "CHRG_ETA", "Bytes",
                val(ValueType.STRING, null, null, null, "77 00", "77 00")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_OBC_CC, B, "AC_CC", "Bytes",
                val(ValueType.STRING, null, null, null, "01", "01")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_OBC_CP, B, "AC_CP", "Bytes",
                val(ValueType.STRING, null, null, null, "02", "02")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_DC_CC2, B, "DC_CC2", "Bytes",
                val(ValueType.STRING, null, null, null, "00", "00")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_TRIP_AVG_ELC, 0, "VCU_PWRCNSAVG1", "Float",
                val(ValueType.DOUBLE, 10.0, null, null, "10.0", "10.0")), now);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_ENERGY_DISP, B, "ENERGY_CONSUMPTION_DISPLAY", "Bytes",
                val(ValueType.STRING, null, null, null, "f8 07 00 01 65 03 00", "f8 07 00 01 65 03 00")), now);

        // Non-zero areaId must be ignored
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_SOC, 1, "INFO_ID_BMSH_BATTSOC", "Float",
                val(ValueType.DOUBLE, 12.0, null, null, "12.0", "12.0")), now);

        // CarSignals verification (odometer native 0.1 km; speed already km/h without 3.6x scaling)
        assertEquals(79.3, CarSignals.get(CarSignals.Q.SOC_DISPLAY).v, 1e-6);
        assertEquals(4.0, CarSignals.get(CarSignals.Q.GEAR).v, 0);
        assertEquals(0.0, CarSignals.get(CarSignals.Q.SPEED).v, 1e-6);
        assertEquals(12345.6, CarSignals.get(CarSignals.Q.ODOMETER).v, 1e-6);
        assertEquals(VehicleProfile.RANGE_RATED, CarSignals.get(CarSignals.Q.RANGE_MODE).v, 0);
        assertEquals(315.0, CarSignals.get(CarSignals.Q.RANGE_RATED).v, 1e-6);

        // Driving speed check: 62.5 km/h in Drive (8) must not be multiplied by 3.6; Park at 62.5 km/h rejected
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_SPEED, 0, "PERF_VEHICLE_SPEED", "Float",
                val(ValueType.DOUBLE, 62.5, null, null, "62.5", "62.5")), now + 100);
        assertFalse(CarSignals.get(CarSignals.Q.GEAR).known());
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_GEAR, 0, "CURRENT_GEAR", "Integer",
                val(ValueType.LONG, null, 8L, null, "8", "8")), now + 100);
        assertEquals(8.0, CarSignals.get(CarSignals.Q.GEAR).v, 0);
        assertEquals(62.5, CarSignals.get(CarSignals.Q.SPEED).v, 1e-6);
        // Restore parked state for stationary charging snapshot check below
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_SPEED, 0, "PERF_VEHICLE_SPEED", "Float",
                val(ValueType.DOUBLE, 0.0, null, null, "0.0", "0.0")), now + 200);
        EvccApiChannel.acceptRecord(capiRec(E22hCapiSignals.PROP_GEAR, 0, "CURRENT_GEAR", "Integer",
                val(ValueType.LONG, null, 4L, null, "4", "4")), now + 200);

        // VehicleBatteryReader snapshot + SchematicData
        VehicleBatteryReader reader = new VehicleBatteryReader(null);
        VehicleBatteryReader.Snapshot snap = reader.read();
        assertTrue(snap.streamConnected);
        assertEquals(79.3, snap.soc, 1e-6);
        assertEquals(303.0, snap.battVoltageV, 1e-6);
        assertEquals(-9.8, snap.battCurrentA, 1e-6);
        assertEquals(23.0, snap.battTempAvgC, 1e-6);
        assertEquals(23.0, snap.batteryTempC, 1e-6);
        assertEquals(14.1, snap.lvBatteryV, 1e-6);
        assertEquals(Boolean.TRUE, snap.dcdcOn);
        assertEquals(-2.9694, reader.packPowerKw(), 1e-3);

        JSONObject pageJson = new JSONObject(snap.toJson())
                .put("signals", new JSONObject(CarSignals.valuesJson()))
                .put("vehicle", new JSONObject(VehicleProfile.json()));
        SchematicData view = new SchematicData(pageJson);
        assertTrue(view.charging);
        assertEquals(SchematicReadings.INLET_AC, view.inlet);
        assertEquals("79.3%", view.soc);
        assertEquals("303.0 V × 9.8 A = 3.0 kW IN", view.powerLine);
        assertEquals("3.4 kW", view.chargePower);
        assertEquals("Full in 1 h 59 min", view.chargeEta);
        assertEquals("14.1 V", view.lvVoltage);
        assertTrue(view.dcOn);
        assertFalse(view.showSoh);
        assertFalse(view.showLvSoc);

        // DataSheet rows: honest CAPI sources, no E245 APVP fallback labels
        List<DataSheet.Row> sheet = DataSheet.rows(pageJson, false);
        assertEquals("23.0 °C", findSheetValue(sheet, "Pack temp avg"));
        assertEquals("12345.6 km", findSheetValue(sheet, "Odometer"));
        assertEquals("10.0 kWh/100km", findSheetValue(sheet, "Car avg electric use"));
        assertEquals("3.4 kW", findSheetValue(sheet, "AC charge power"));
        for (DataSheet.Row r : sheet) {
            assertFalse("Unexpected E245 source on E22H: " + r.item + " -> " + r.source,
                    r.source.contains("HvBattUDc") || r.source.contains("VehBattUSysU"));
        }

        // Diagnostic rows all have Chinese translations
        List<EvccApiChannel.PropertyRow> diagRows = EvccApiChannel.statusSnapshot().properties;
        assertFalse(diagRows.isEmpty());
        for (EvccApiChannel.PropertyRow pr : diagRows) {
            assertTrue("Missing Chinese translation for E22H diagnostic label: " + pr.label,
                    I18n.table().containsKey(pr.label));
        }

        // Switching to Galaxy E5 must not leak E22H CAPI values
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertNull(EvccApiChannel.reading(VehicleBatteryReader.BATT_VOLTAGE_V, 50, 1000));
    }

    private static String findSheetValue(List<DataSheet.Row> rows, String item) {
        for (DataSheet.Row r : rows) if (item.equals(r.item)) return r.value;
        throw new AssertionError("Missing DataSheet row: " + item);
    }
}
