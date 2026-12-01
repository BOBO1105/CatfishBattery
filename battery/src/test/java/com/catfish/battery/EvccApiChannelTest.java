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
import com.catfish.battery.EvccApiProtocol.SourceState;
import com.catfish.battery.EvccApiProtocol.Status;
import com.catfish.battery.EvccApiProtocol.Value;
import com.catfish.battery.EvccApiProtocol.ValueType;

import org.junit.After;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

/** Unit tests for EVCC Open API decoding, EVCC-first preference, and per-property fallback to built-in channels. */
public class EvccApiChannelTest {

    @After
    public void tearDown() {
        EvccApiChannel.resetForTest();
        VhalStream.floats().clear();
        VhalStream.ints().clear();
        PackEnergy.setLatest(null);
        VehicleProfile.reset();
        CarSignals.carGear = null;
        I18n.setZh(false);
    }

    private static Value numVal(String type, Double d, Long l, Boolean b, String s, boolean init, String status) {
        return new Value(type, s, l, d, b, s, s == null ? "" : s, init, status, 1_000L);
    }

    private static PropertyRecord rec(PropertySelector sel, String source, String name, Value val, String status) {
        PropertyDescriptor desc = new PropertyDescriptor(source, 0L, "", Collections.emptyList(), "", name,
                null, "", "", 0, "", "", "R", "", Collections.emptyList(), null, 1L);
        return new PropertyRecord("", sel, source, desc, val, status, "", Collections.emptyList());
    }

    @Test
    public void parsesTypedNumericValuesAndRejectsUninitialized() {
        assertEquals(60.85, EvccApiProtocol.parseDouble(numVal(ValueType.DOUBLE, 60.85, null, null, null, true, Status.AVAILABLE)), 1e-6);
        assertEquals(8.0, EvccApiProtocol.parseDouble(numVal(ValueType.LONG, null, 8L, null, null, true, Status.AVAILABLE)), 0);
        assertEquals(1.0, EvccApiProtocol.parseDouble(numVal(ValueType.BOOLEAN, null, null, true, null, true, Status.AVAILABLE)), 0);
        assertEquals(0.0, EvccApiProtocol.parseDouble(numVal(ValueType.BOOLEAN, null, null, false, null, true, Status.AVAILABLE)), 0);
        assertEquals(4.0, EvccApiProtocol.parseDouble(numVal(ValueType.STRING, null, null, null, "4 (PARK)", true, Status.AVAILABLE)), 0);
        assertEquals(26220.0, EvccApiProtocol.parseDouble(numVal(ValueType.STRING, null, null, null, "26220", true, Status.OK)), 0);

        // Uninitialized or PENDING must never decode as 0
        assertTrue(Double.isNaN(EvccApiProtocol.parseDouble(numVal(ValueType.DOUBLE, 0.0, null, null, null, false, Status.PENDING))));
        assertTrue(Double.isNaN(EvccApiProtocol.parseDouble(numVal(ValueType.LONG, null, 0L, null, null, true, Status.UNAVAILABLE))));
        assertTrue(Double.isNaN(EvccApiProtocol.parseDouble(numVal(ValueType.STRING, null, null, null, "not-a-number", true, Status.AVAILABLE))));
    }

    @Test
    public void parsesJsonAndApvpStructIntArraysForCellPayloads() {
        Value v = numVal(ValueType.JSON, null, null, null, "[1, 0, 119, 116, 15, 224]", true, Status.AVAILABLE);
        assertArrayEquals(new int[] { 1, 0, 119, 116, 15, 224 }, EvccApiProtocol.parseIntArray(v));
        assertNull(EvccApiProtocol.parseIntArray(numVal(ValueType.JSON, null, null, null, "[1, 2]", false, Status.PENDING)));

        // EVCC ApvpSignalManager.formatStructBytes() format for PAUInt8ArrayFuncType24
        Value structOk = numVal(ValueType.STRING, null, null, null,
                "availability=0(AVAILABLE), data=[1, 0, 119, 116, 0, 0, 1, 3, 119, 1, 103, 32], format=0, status=0",
                true, Status.AVAILABLE);
        assertArrayEquals(new int[] { 1, 0, 119, 116, 0, 0, 1, 3, 119, 1, 103, 32 }, EvccApiProtocol.parseIntArray(structOk));

        // Any non-zero availability/format/status flag must be rejected just like ApvpBatteryStream.structData()
        Value badAvail = numVal(ValueType.STRING, null, null, null,
                "availability=1(UNAVAILABLE), data=[1, 0, 119, 116], format=0, status=0", true, Status.AVAILABLE);
        assertNull(EvccApiProtocol.parseIntArray(badAvail));
        Value badStatus = numVal(ValueType.STRING, null, null, null,
                "availability=0, data=[1, 0, 119, 116], format=0, status=2", true, Status.AVAILABLE);
        assertNull(EvccApiProtocol.parseIntArray(badStatus));
    }

    @Test
    public void normalizesEvccVhalGearNameTypoAndPromotesPendingSource() {
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        EvccApiChannel.handleSourceState(0, new SourceState(Source.VHAL, Status.PENDING, "connecting", 1L, 1_000L));

        // EVCC's VhalPropertyNames mislabels 0x11400400 (GEAR_SELECTION) as HVAC_FAN_SPEED
        PropertyDescriptor gearDesc = new PropertyDescriptor(Source.VHAL, CarSignals.GEAR_SELECTION, "289408000",
                Collections.emptyList(), "0x11400400", "HVAC_FAN_SPEED", null, "", "", 0, "", "INT32", "R", "",
                Collections.emptyList(), null, 1L);
        PropertyRecord gearRec = new PropertyRecord("", PropertySelector.byId(CarSignals.GEAR_SELECTION), Source.VHAL,
                gearDesc, numVal(ValueType.LONG, null, 4L, null, "4", true, Status.AVAILABLE), Status.OK, "",
                Collections.emptyList());
        EvccApiChannel.acceptRecord(gearRec, 2_000L);

        CarSignals.Value g = CarSignals.get(CarSignals.Q.GEAR);
        assertEquals(4.0, g.v, 0.001);
        assertEquals("EVCC · VHAL GEAR_SELECTION", g.source);

        // Delivering a usable VHAL record promotes VHAL from PENDING to AVAILABLE
        EvccApiChannel.StatusSnapshot snap = EvccApiChannel.statusSnapshot();
        boolean vhalAvailable = false;
        for (SourceState ss : snap.evccSources) {
            if (Source.VHAL.equals(ss.source) && Status.AVAILABLE.equals(ss.state)) vhalAvailable = true;
        }
        assertTrue(vhalAvailable);
    }

    @Test
    public void ignoresDeadApvpZeroEnergyLeftAndPrefersCanOverApvp() {
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        long now = System.currentTimeMillis();

        // E245 APVP exposes HvBattEgyAvlDcha1 as dead 0 when CAN is off
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("HvBattEgyAvlDcha1"), Source.APVP, "HvBattEgyAvlDcha1",
                numVal(ValueType.LONG, null, 0L, null, "0", true, Status.AVAILABLE), Status.OK), now);

        // Must NOT report bogus 0.00 kWh from APVP; falls back to unavailable when native CAN is also absent
        assertFalse(CarSignals.get(CarSignals.Q.ENERGY_LEFT).known());

        // When native CAN has live data, ENERGY_LEFT falls back to native CAN instead of APVP's dead 0
        PackEnergy.setLatest(new PackEnergy.Reading(24_000, 36_000, 99.0, now));
        CarSignals.Value fallback = CarSignals.get(CarSignals.Q.ENERGY_LEFT);
        assertEquals(24_000.0, fallback.v, 0.1);
        assertTrue(fallback.source.startsWith("CAN"));

        // When EVCC CAN delivers live HvBattEgyAvlDcha1 + HvBattEgyAvlChrg1, EVCC CAN beats both APVP 0 and native fallback
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("HvBattEgyAvlDcha1", Source.CAN), Source.CAN, "HvBattEgyAvlDcha1",
                numVal(ValueType.DOUBLE, 25_500.0, null, null, null, true, Status.AVAILABLE), Status.OK), now);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("HvBattEgyAvlChrg1", Source.CAN), Source.CAN, "HvBattEgyAvlChrg1",
                numVal(ValueType.DOUBLE, 34_500.0, null, null, null, true, Status.AVAILABLE), Status.OK), now);
        CarSignals.Value evccCan = CarSignals.get(CarSignals.Q.ENERGY_LEFT);
        assertEquals(25_500.0, evccCan.v, 0.1);
        assertTrue(evccCan.source.startsWith("EVCC · CAN"));
    }

    @Test
    public void summaryLineDoesNotDuplicateEvccPrefix() {
        I18n.setZh(true);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.SERVICE_DISABLED);
        String s = EvccApiChannel.summaryLine();
        assertFalse("Should not repeat EVCC prefix: " + s, s.startsWith("EVCC · EVCC"));
        assertTrue(s.startsWith("EVCC"));
    }

    @Test
    public void isUsableAcceptsOkRecordWithAvailableInitializedValue() {
        // Matches EVCC's EvccApiPropertyRuntime: record.status=OK, value.status=AVAILABLE, initialized=true
        PropertyRecord ok = rec(PropertySelector.byName("HvBattSoc"), Source.APVP, "HvBattSoc",
                numVal(ValueType.DOUBLE, 72.5, null, null, null, true, Status.AVAILABLE), Status.OK);
        assertTrue(EvccApiProtocol.isUsable(ok));

        PropertyRecord pending = rec(PropertySelector.byName("HvBattSoc"), Source.APVP, "HvBattSoc",
                numVal(ValueType.NULL, null, null, null, null, false, Status.PENDING), Status.PENDING);
        assertFalse(EvccApiProtocol.isUsable(pending));
    }

    @Test
    public void evccModePrefersEvccAndFallsBackPerPropertyToBuiltIn() {
        // Built-in native VHAL has speed (20 m/s = 72 km/h) and odometer (12345 km)
        VhalStream.floats().put(CarSignals.PERF_VEHICLE_SPEED, 20.0f);
        VhalStream.floats().put(CarSignals.PERF_ODOMETER, 12345.0f);

        // Native mode: ignores EVCC values completely
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.NATIVE, EvccApiChannel.State.DISABLED);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byId(CarSignals.PERF_VEHICLE_SPEED), Source.CAPI, "PERF_VEHICLE_SPEED",
                numVal(ValueType.DOUBLE, 30.0, null, null, null, true, Status.AVAILABLE), Status.OK), 10_000L);
        CarSignals.Value nativeSpeed = CarSignals.get(CarSignals.Q.SPEED);
        assertEquals(72.0, nativeSpeed.v, 0.01);
        assertTrue(nativeSpeed.source.startsWith("VHAL"));

        // Switch to EVCC mode: speed comes from EVCC (30 m/s = 108 km/h), while odometer falls back to built-in VHAL!
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        CarSignals.Value evccSpeed = CarSignals.get(CarSignals.Q.SPEED);
        assertEquals(108.0, evccSpeed.v, 0.01);
        assertTrue(evccSpeed.source.startsWith("EVCC · CAPI"));

        CarSignals.Value fallbackOdo = CarSignals.get(CarSignals.Q.ODOMETER);
        assertEquals(12345.0, fallbackOdo.v, 0.01);
        assertTrue(fallbackOdo.source.startsWith("VHAL"));

        // StatusSnapshot marks Speed as EVCC and Odometer as FALLBACK
        EvccApiChannel.StatusSnapshot snap = EvccApiChannel.statusSnapshot();
        EvccApiChannel.PropertyRow speedRow = findRow(snap.properties, "Speed");
        EvccApiChannel.PropertyRow odoRow = findRow(snap.properties, "Odometer");
        assertEquals(EvccApiChannel.Route.EVCC, speedRow.route);
        assertEquals(EvccApiChannel.Route.FALLBACK, odoRow.route);
        assertTrue(snap.evccCount >= 1);
        assertTrue(snap.fallbackCount >= 1);
    }

    @Test
    public void sourceBecomingUnavailableTriggersImmediateFallback() {
        VhalStream.floats().put(CarSignals.PERF_VEHICLE_SPEED, 10.0f); // 36 km/h native
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byId(CarSignals.PERF_VEHICLE_SPEED), Source.VHAL, "PERF_VEHICLE_SPEED",
                numVal(ValueType.DOUBLE, 25.0, null, null, null, true, Status.AVAILABLE), Status.OK), 20_000L);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("HvBattUDc"), Source.APVP, "HvBattUDc",
                numVal(ValueType.DOUBLE, 380.5, null, null, null, true, Status.AVAILABLE), Status.OK), 20_000L);

        assertEquals(90.0, CarSignals.value(CarSignals.Q.SPEED), 0.01);
        assertEquals(380.5, EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000), 0.01);

        // VHAL source in EVCC goes unavailable: speed immediately falls back to native, while APVP voltage stays live!
        EvccApiChannel.handleSourceState(0, new SourceState(Source.VHAL, Status.UNAVAILABLE, "offline", 1L, 21_000L));
        assertEquals(36.0, CarSignals.value(CarSignals.Q.SPEED), 0.01);
        assertEquals(380.5, EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000), 0.01);
    }

    @Test
    public void evccCanEnergyAndCellsFeedProfileAndPackEnergy() {
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        long now = System.currentTimeMillis();
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("HvBattEgyAvlDcha1"), Source.CAN, "HvBattEgyAvlDcha1",
                numVal(ValueType.DOUBLE, 26_220.0, null, null, null, true, Status.AVAILABLE), Status.OK), now);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("HvBattEgyAvlChrg1"), Source.CAN, "HvBattEgyAvlChrg1",
                numVal(ValueType.DOUBLE, 16_980.0, null, null, null, true, Status.AVAILABLE), Status.OK), now);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("HvBattEgyCdn"), Source.CAN, "HvBattEgyCdn",
                numVal(ValueType.DOUBLE, 95.5, null, null, null, true, Status.AVAILABLE), Status.OK), now);

        PackEnergy.Reading bms = PackEnergy.latest();
        assertNotNull(bms);
        assertEquals(26_220.0, bms.leftWh, 0.1);
        assertEquals(43_200.0, bms.usableWh(), 0.1);
        assertEquals(95.5, bms.sohPct, 0.01);

        // PA_HvBattCellUIInfo_Res frame 0 (116 cells) + frame 3 (cell 1 = 3300 mV -> packed = 3300 << 3 = 26400 = 0x67, 0x20)
        Value cellArr = numVal(ValueType.JSON, null, null, null,
                "[1, 0, 119, 116, 0, 0, 1, 3, 119, 1, 103, 32]", true, Status.AVAILABLE);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("PA_HvBattCellUIInfo_Res"), Source.APVP,
                "PA_HvBattCellUIInfo_Res", cellArr, Status.OK), now);
        List<VehicleBatteryReader.CellSample> cells = EvccApiChannel.cells();
        assertEquals(1, cells.size());
        assertEquals(1, cells.get(0).cell);
        assertEquals(3300, cells.get(0).millivolts);
    }

    @Test
    public void defaultModeIsEvccAndNativeParsesExplicitly() {
        assertEquals(EvccApiChannel.Mode.EVCC, EvccApiChannel.Mode.parse(null));
        assertEquals(EvccApiChannel.Mode.EVCC, EvccApiChannel.Mode.parse(""));
        assertEquals(EvccApiChannel.Mode.EVCC, EvccApiChannel.Mode.parse("evcc"));
        assertEquals(EvccApiChannel.Mode.NATIVE, EvccApiChannel.Mode.parse("native"));
    }

    @Test
    public void pickRangeHandlesNullVhalWithoutUnboxingNpe() {
        assertEquals(375.0, VehicleBatteryReader.pickRange(null, null, 375.0), 0.01);
        assertNull(VehicleBatteryReader.pickRange(null, null, null));
        assertEquals(380.0, VehicleBatteryReader.pickRange(null, 380.0, 375.0), 0.01);
        EvccApiChannel.Reading ev = new EvccApiChannel.Reading(382.0, Source.VHAL, "RANGE_REMAINING", 1_000L);
        assertEquals(382.0, VehicleBatteryReader.pickRange(ev, 380.0, 375.0), 0.01);
    }

    private static EvccApiChannel.PropertyRow findRow(List<EvccApiChannel.PropertyRow> rows, String label) {
        for (EvccApiChannel.PropertyRow r : rows) if (label.equals(r.label)) return r;
        throw new AssertionError("Missing property row: " + label);
    }
}
