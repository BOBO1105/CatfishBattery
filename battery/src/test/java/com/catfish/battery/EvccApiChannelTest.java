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
        PackEnergy.setHiResOdometerForTest(Double.NaN, 0);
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
    public void aGeea3HybridKeepsTheValuesOfItsHybridBindings() {
        // 1.9.6 subscribed these on the 2026 Lynk 08 / Starship 7 but dropped every value for want of a key
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08_2026);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        long now = System.currentTimeMillis();
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("SENSOR_TYPE_ENDURANCE_MILEAGE_EV"), Source.VHAL,
                "SENSOR_TYPE_ENDURANCE_MILEAGE_EV", numVal(ValueType.DOUBLE, 111.0, null, null, null, true, Status.AVAILABLE), Status.OK), now);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("TYPE_FUEL_PERCENTAGE"), Source.VHAL,
                "TYPE_FUEL_PERCENTAGE", numVal(ValueType.LONG, null, 16L, null, null, true, Status.AVAILABLE), Status.OK), now);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("EngNSafeEngN"), Source.APVP,
                "EngNSafeEngN", numVal(ValueType.DOUBLE, 1450.0, null, null, null, true, Status.AVAILABLE), Status.OK), now);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("WhlMotSysUdc"), Source.APVP,
                "WhlMotSysUdc", numVal(ValueType.DOUBLE, 410.5, null, null, null, true, Status.AVAILABLE), Status.OK), now);
        assertEquals(111.0, EvccApiChannel.reading(VehicleBatteryReader.EV_RANGE_KM, 0, 1500).value, 0);
        assertEquals(16.0, EvccApiChannel.reading(VehicleBatteryReader.FUEL_PERCENT, 0, 100).value, 0);
        assertEquals(1450.0, EvccApiChannel.reading(ApvpBatteryStream.DX11_ENGINE_RPM, 0, 10000).value, 0);
        assertEquals(410.5, EvccApiChannel.reading(ApvpBatteryStream.WHL_MOT_V, 0, 1000).value, 0);
        // a Galaxy E5 never subscribes them, nor reads them
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertEquals(null, EvccApiChannel.reading(VehicleBatteryReader.EV_RANGE_KM, 0, 1500));
    }

    @Test
    public void geea3DiagnosticSnapshotIncludesHybridValuesAndSeparatesElectricRange() {
        for (VehicleProfile.Model model : new VehicleProfile.Model[] {
                VehicleProfile.Model.LYNK_08_2026, VehicleProfile.Model.STARSHIP_7 }) {
            EvccApiChannel.resetForTest();
            VehicleProfile.setDetectedModel(model);
            EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
            String[] names = { "SENSOR_TYPE_ENDURANCE_MILEAGE_EV", "SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL",
                    "TYPE_FUEL_PERCENTAGE", "EngNSafeEngN", "WhlMotSysUdc", "WhlMotSysIdc", "RANGE_REMAINING" };
            double[] values = { 125, 330, 40, 1200, 400, -12.5, 455 };
            String[] labels = { "Electric range", "Fuel range", "Fuel level", "Engine speed",
                    "Traction motor voltage", "Traction motor current", "Combined range" };
            String[] formatted = { "125 km", "330 km", "40 %", "1200 rpm", "400.0 V", "−12.5 A", "455 km" };
            for (int i = 0; i < names.length; i++) {
                // A descriptor-only reply must resolve too, without a requested selector or a fixed vendor ID.
                String source = i >= 3 && i <= 5 ? Source.APVP : Source.VHAL;
                EvccApiChannel.acceptRecord(rec(null, source, names[i],
                        numVal(ValueType.DOUBLE, values[i], null, null, null, true, Status.AVAILABLE), Status.OK),
                        System.currentTimeMillis());
            }
            List<EvccApiChannel.PropertyRow> rows = EvccApiChannel.statusSnapshot().properties;
            for (int i = 0; i < labels.length; i++) {
                EvccApiChannel.PropertyRow row = findRow(rows, labels[i]);
                assertEquals(model + " " + labels[i], EvccApiChannel.Route.EVCC, row.route);
                assertEquals(formatted[i], row.valueText);
                assertTrue(row.sourceDetail.contains(names[i]));
                assertTrue("Chinese translation: " + labels[i], I18n.table().containsKey(labels[i]));
            }
        }
    }

    @Test
    public void missingHybridValuesStayUnavailableAndDoNotAppearOnTheE5() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08_2026);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("EngNSafeEngN"), Source.APVP, "EngNSafeEngN",
                numVal(ValueType.DOUBLE, 0.0, null, null, null, false, Status.PENDING), Status.PENDING),
                System.currentTimeMillis());
        List<EvccApiChannel.PropertyRow> rows = EvccApiChannel.statusSnapshot().properties;
        for (String label : new String[] { "Electric range", "Fuel range", "Fuel level", "Engine speed",
                "Traction motor voltage", "Traction motor current", "Combined range" }) {
            EvccApiChannel.PropertyRow row = findRow(rows, label);
            assertEquals(EvccApiChannel.Route.UNAVAILABLE, row.route);
            assertEquals(UiFormat.MISSING, row.valueText);
        }
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        rows = EvccApiChannel.statusSnapshot().properties;
        assertNotNull(findRow(rows, "Car range"));
        for (EvccApiChannel.PropertyRow row : rows) assertFalse("Hybrid".equals(row.group));
    }

    @Test
    public void evccsWholeKmOdometerDoesNotHideTheAppsOwnTenthFromCan() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08_2026);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        long now = System.currentTimeMillis();
        EvccApiChannel.acceptRecord(rec(PropertySelector.byId(CarSignals.PERF_ODOMETER), Source.VHAL,
                "PERF_ODOMETER", numVal(ValueType.DOUBLE, 12883.0, null, null, null, true, Status.AVAILABLE), Status.OK), now);
        assertEquals(12883.0, CarSignals.get(CarSignals.Q.ODOMETER).v, 0); // EVCC's CAN off, no canspi reading yet
        PackEnergy.setHiResOdometerForTest(12883.7, now);
        CarSignals.Value odo = CarSignals.get(CarSignals.Q.ODOMETER);
        assertEquals(12883.7, odo.v, 1e-9);
        assertTrue(odo.source.contains("0.1 km"));
        PackEnergy.setHiResOdometerForTest(Double.NaN, 0);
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

    @Test
    public void galaxyHighResolutionOdometerNeverSuppliesDx11Distance() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        PropertySelector backup = PropertySelector.byName("BkpOfDstTrvldHiResl", Source.CAN);
        EvccApiChannel.acceptRecord(rec(PropertySelector.byId(CarSignals.PERF_ODOMETER), Source.VHAL,
                "PERF_ODOMETER", floating(5210), Status.OK), 10);
        EvccApiChannel.acceptRecord(rec(backup, Source.CAN, "BkpOfDstTrvldHiResl", floating(5210.8), Status.OK), 11);
        CarSignals.Value fromCan = CarSignals.get(CarSignals.Q.ODOMETER);
        assertEquals(5210.8, fromCan.v, 0.0001);
        assertTrue(fromCan.source.contains("BkpOfDstTrvldHiResl"));
        assertTrue(EvccApiChannel.buildSelectors(Collections.emptyList()).contains(backup));

        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        assertFalse(EvccApiChannel.buildSelectors(Collections.emptyList()).contains(backup));
        assertFalse(CarSignals.get(CarSignals.Q.ODOMETER).known());
        assertNull(EvccApiChannel.reading(EvccApiChannel.CAN_ODOMETER_HIRES, 0, 2_000_000));
    }

    private static PropertyRecord modelRecord(String source, String descriptorSource, long id, int area, String type, Value value) {
        PropertyDescriptor d = new PropertyDescriptor(descriptorSource, id, "", Collections.emptyList(), "", "INFO_MODEL",
                "", "", "", area, "", type, "R", "STATIC", Collections.emptyList(), null, 1);
        return new PropertyRecord("", globalVhal(CarProps.INFO_MODEL), source, d, value, Status.OK, "", Collections.emptyList());
    }

    @Test
    public void modelIdentityRequiresAnAvailableGlobalVhalStringAndAllowsStaticTimestampZero() {
        Value reported = new Value(ValueType.STRING, " SiEngine ", null, null, null, null, "", true, Status.AVAILABLE, 0);
        assertEquals("SiEngine", EvccApiChannel.infoModel(modelRecord(Source.VHAL, Source.VHAL, CarProps.INFO_MODEL, 0, "String", reported)));
        for (PropertyRecord wrong : new PropertyRecord[] {
                modelRecord(Source.APVP, Source.VHAL, CarProps.INFO_MODEL, 0, "String", reported),
                modelRecord(Source.VHAL, Source.APVP, CarProps.INFO_MODEL, 0, "String", reported),
                modelRecord(Source.VHAL, Source.VHAL, CarProps.INFO_MODEL, 1, "String", reported),
                modelRecord(Source.VHAL, Source.VHAL, CarProps.INFO_MODEL + 1, 0, "String", reported),
                modelRecord(Source.VHAL, Source.VHAL, CarProps.INFO_MODEL, 0, "Int32", reported),
                modelRecord(Source.VHAL, Source.VHAL, CarProps.INFO_MODEL, 0, "String", floating(999722)),
                modelRecord(Source.VHAL, Source.VHAL, CarProps.INFO_MODEL, 0, "String",
                        numVal(ValueType.STRING, null, null, null, "DX11", false, Status.PENDING)),
                modelRecord(Source.VHAL, Source.VHAL, CarProps.INFO_MODEL, 0, "String",
                        numVal(ValueType.STRING, null, null, null, "DX11", true, Status.UNAVAILABLE)) }) {
            assertNull(EvccApiChannel.infoModel(wrong));
        }
        assertFalse(EvccApiChannel.buildSelectors(Collections.emptyList()).contains(globalVhal(CarProps.INFO_MODEL)));
        useDx11();
        assertFalse(EvccApiChannel.buildSelectors(Collections.emptyList()).contains(globalVhal(CarProps.INFO_MODEL)));
    }

    private static void useDx11() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
    }

    private static PropertyRecord dx11(PropertySelector requested, String src, int id, String name, int area, Value value) {
        PropertyDescriptor descriptor = new PropertyDescriptor(src, id, "", Collections.emptyList(), "", name,
                null, "", "", area, "", ValueType.LONG.equals(value.type) ? "Int32" : "Float", "R", "",
                Collections.emptyList(), null, 1);
        return new PropertyRecord("", requested, src, descriptor, value, Status.OK, "", Collections.emptyList());
    }

    private static Value floating(double n) {
        return numVal(ValueType.DOUBLE, n, null, null, null, true, Status.AVAILABLE);
    }

    private static PropertySelector globalVhal(int id) {
        return new PropertySelector((long) id, "", Source.VHAL, 0, null);
    }

    @Test
    public void dx11SubscribesToGlobalVhalAndFirmwareNamedApvpOnly() {
        useDx11();
        List<PropertySelector> selectors = EvccApiChannel.buildSelectors(Collections.emptyList());
        assertTrue(selectors.contains(globalVhal(Lynk08Vhal.ELECTRIC_RANGE)));
        assertTrue(selectors.contains(globalVhal(Lynk08Vhal.CAPACITY_WH)));
        assertTrue(selectors.contains(new PropertySelector((long) Lynk08Vhal.TRIP_AVG_ELC_ID, "", Source.VHAL, 1, null)));
        assertFalse(selectors.contains(globalVhal(CarSignals.EV_BATTERY_LEVEL)));
        for (PropertySelector selector : selectors) {
            if (Source.APVP.equals(selector.source)) {
                assertEquals(Integer.valueOf(0), selector.areaId);
                assertNull(selector.id);
                assertFalse(selector.name.isEmpty());
                assertFalse(selector.name.contains("HvBattCellUI"));
                assertFalse(selector.name.equals("HvBattSoc"));
            } else {
                assertEquals(Source.VHAL, selector.source);
                assertNotNull(selector.id);
                assertTrue(selector.name.isEmpty());
                assertNotNull(Lynk08Vhal.byIdAndArea(selector.id.intValue(), selector.areaId));
            }
        }
        VehicleProfile.setManual(VehicleProfile.Model.GALAXY_E5);
        assertTrue(EvccApiChannel.buildSelectors(Collections.emptyList()).isEmpty());
    }

    @Test
    public void dx11TracksPackByNameAndDoesNotReuseUnprovenCanOrCellLayouts() {
        useDx11();
        EvccApiChannel.acceptRecord(dx11(null, Source.APVP, 308282720, "HvBattUDc", 0, floating(396)), 10);
        assertEquals(396, EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000), 0);
        EvccApiChannel.acceptRecord(dx11(null, Source.APVP, 308282721, "HvBattUDc", 0, floating(392)), 20);
        assertEquals(392, EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000), 0);

        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.CAPACITY_WH,
                "INFO_EV_BATTERY_CAPACITY", 0, floating(44_100)), 30);
        assertEquals(44.1, VehicleProfile.energyKwh(), 0.0001);
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, CarSignals.EV_BATTERY_LEVEL,
                "EV_BATTERY_LEVEL", 0, floating(150_000)), 30);
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, VehicleBatteryReader.RANGE_KM,
                "RANGE_REMAINING", 0, floating(520)), 30);
        assertNull(EvccApiChannel.scalar(CarSignals.EV_BATTERY_LEVEL, 0, 200_000));
        // RANGE_REMAINING populates combined range and never leaks into electric RANGE_KM.
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.RANGE_KM, 0, 1500));
        assertEquals(520, EvccApiChannel.scalar(Lynk08Vhal.KEY_COMBINED_RANGE, 0, 3000), 0);
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.ELECTRIC_RANGE,
                "SENSOR_TYPE_ENDURANCE_MILEAGE_EV", 0, floating(137)), 30);
        assertEquals(137, EvccApiChannel.scalar(VehicleBatteryReader.RANGE_KM, 0, 1500), 0);

        // Multi-area trip consumption accepts area=1 only and rejects area=2.
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.TRIP_AVG_ELC_ID,
                "TYPE_AVG_ENERGY_CONSUMPTION", 2, floating(0.0)), 31);
        assertNull(EvccApiChannel.scalar(Lynk08Vhal.TRIP_AVG_ELC_ID, 0, 200));
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.TRIP_AVG_ELC_ID,
                "TYPE_AVG_ENERGY_CONSUMPTION", 1, floating(17.8)), 32);
        assertEquals(17.8, EvccApiChannel.scalar(Lynk08Vhal.TRIP_AVG_ELC_ID, 0, 200), 0.001);

        EvccApiChannel.acceptRecord(rec(PropertySelector.byName("HvBattEgyCdn", Source.CAN), Source.CAN,
                "HvBattEgyCdn", floating(96.5), Status.OK), 40);
        Value cells = numVal(ValueType.JSON, null, null, null, "[1,0,119,116,0,0,1,3,119,1,103,32]", true, Status.AVAILABLE);
        EvccApiChannel.acceptRecord(dx11(null, Source.APVP, 1, "PA_HvBattCellUIInfo_Res", 0, cells), 40);
        assertNull(EvccApiChannel.bmsSohPct());
        assertTrue(EvccApiChannel.cells().isEmpty());
        assertEquals(0, VehicleProfile.seenCells());
    }

    @Test
    public void dx11ValidatesDescriptorAndValueThenFallsBackWithinDisplaySoc() {
        useDx11();
        PropertySelector apvp = new PropertySelector(null, "DispHvBattLvlOfChrg", Source.APVP, 0, null);
        PropertySelector vhal = globalVhal(Lynk08Vhal.DISPLAY_PERCENT);
        String display = "TYPE_EV_BATTERY_PERCENTAGE";
        EvccApiChannel.acceptRecord(dx11(apvp, Source.APVP, 308282691, apvp.name, 0, floating(76.6)), 10);
        EvccApiChannel.acceptRecord(dx11(vhal, Source.VHAL, Lynk08Vhal.DISPLAY_PERCENT, display, 0, floating(77)), 20);
        EvccApiChannel.Reading chosen = EvccApiChannel.reading(CarSignals.TYPE_EV_BATTERY_PERCENTAGE, 0, 100);
        assertEquals(Source.VHAL, chosen.source);
        assertEquals(77, chosen.value, 0);
        for (PropertyRecord bad : new PropertyRecord[] {
                dx11(vhal, Source.VHAL, Lynk08Vhal.DISPLAY_PERCENT, display, 1, floating(11)),
                dx11(vhal, Source.CAPI, Lynk08Vhal.DISPLAY_PERCENT, display, 0, floating(11)),
                dx11(vhal, Source.VHAL, Lynk08Vhal.CAPACITY_WH, display, 0, floating(11)),
                dx11(vhal, Source.VHAL, Lynk08Vhal.DISPLAY_PERCENT, display, 0,
                        numVal(ValueType.BOOLEAN, null, null, true, null, true, Status.AVAILABLE)),
                dx11(vhal, Source.VHAL, Lynk08Vhal.DISPLAY_PERCENT, display, 0,
                        numVal(ValueType.DOUBLE, 0.0, null, null, null, false, Status.PENDING)) }) {
            EvccApiChannel.acceptRecord(bad, 30);
            chosen = EvccApiChannel.reading(CarSignals.TYPE_EV_BATTERY_PERCENTAGE, 0, 100);
            assertEquals(Source.APVP, chosen.source);
            assertEquals(76.6, chosen.value, 0);
        }
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.SOC_APVP, 0, 100));
        EvccApiChannel.handleSourceState(0, new SourceState(Source.APVP, Status.UNAVAILABLE, "", 2, 40));
        assertNull(EvccApiChannel.scalar(CarSignals.TYPE_EV_BATTERY_PERCENTAGE, 0, 100));
    }

    @Test
    public void dx11DecodesChargingEnumsApvpEnumsRangeModeAndOdometerFallback() {
        useDx11();
        for (int[] sample : new int[][] { {15, 21}, {2, 19}, {0, 10} }) {
            EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.CHARGE_STATE,
                    "CHARGE_FUNC_CHARGING_DISCHARGING_STATE", 0, integer(sample[0])), 100);
            EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.CONNECTOR_STATE,
                    "CHARGE_FUNC_CHARGING_PLUG_STATE", 0, integer(sample[1])), 100);
            List<EvccApiChannel.PropertyRow> rows = EvccApiChannel.statusSnapshot().properties;
            assertEquals(EvccApiChannel.Route.EVCC, findRow(rows, "Charge state").route);
            assertEquals(I18n.t(sample[0] == 15 ? "DC CHARGE" : sample[0] == 2 ? "AC CHARGE" : "Idle"),
                    findRow(rows, "Charge state").valueText);
            assertEquals(I18n.t(sample[1] == 10 ? "Disconnected" : "Connected"),
                    findRow(rows, "Charge connector").valueText);
        }
        // Out-of-range enum or wrong floating type still rejected.
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.CHARGE_STATE,
                "CHARGE_FUNC_CHARGING_DISCHARGING_STATE", 0, integer(32)), 101);
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.CONNECTOR_STATE,
                "CHARGE_FUNC_CHARGING_PLUG_STATE", 0, integer(32)), 101);
        assertNull(EvccApiChannel.scalar(Lynk08Vhal.CHARGE_STATE, 0, 31));
        assertNull(EvccApiChannel.scalar(Lynk08Vhal.CONNECTOR_STATE, 0, 31));
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.CHARGE_STATE,
                "CHARGE_FUNC_CHARGING_DISCHARGING_STATE", 0, floating(15)), 102);
        assertNull(EvccApiChannel.scalar(Lynk08Vhal.CHARGE_STATE, 0, 31));

        // APVP enum strings ("1 (ConversionToLVSide)") and doubled/halved names decode over EVCC without fallback.
        PropertyDescriptor dcdcDesc = new PropertyDescriptor(Source.APVP, 306185733, "", Collections.emptyList(), "",
                "DcDcActvd", null, "", "", 0, "", "ENUM", "R", "", Collections.emptyList(), null, 1);
        Value dcdcEnum = numVal(ValueType.STRING, null, null, null, "1 (ConversionToLVSide)", true, Status.AVAILABLE);
        EvccApiChannel.acceptRecord(new PropertyRecord("", new PropertySelector(null, "DcDcActvd", Source.APVP, 0, null),
                Source.APVP, dcdcDesc, dcdcEnum, Status.OK, "", Collections.emptyList()), 103);
        assertEquals(1.0, EvccApiChannel.scalar(VehicleBatteryReader.DCDC_ACTIVE, 0, 1), 0);

        PropertyDescriptor relayDesc = new PropertyDescriptor(Source.APVP, 306185749, "", Collections.emptyList(), "",
                "HvSysRlySts", null, "", "", 0, "", "ENUM", "R", "", Collections.emptyList(), null, 1);
        Value relayEnum = numVal(ValueType.STRING, null, null, null, "1 (Clsd)", true, Status.AVAILABLE);
        EvccApiChannel.acceptRecord(new PropertyRecord("", new PropertySelector(null, "HvSysRlyStsHvSysRlySts", Source.APVP, 0, null),
                Source.APVP, relayDesc, relayEnum, Status.OK, "", Collections.emptyList()), 104);
        assertEquals(1.0, EvccApiChannel.scalar(306185657, 0, 3), 0);

        // VHAL PERF_ODOMETER fallback, CHARGE_FUNC_CHARGING_SOC, and APVP ShowTypOfDTESet (Rated mode).
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, CarSignals.PERF_ODOMETER,
                "PERF_ODOMETER", 0, floating(73247)), 105);
        assertEquals(73247.0, CarSignals.get(CarSignals.Q.ODOMETER).v, 0);
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.CHARGE_TARGET_SOC,
                "CHARGE_FUNC_CHARGING_SOC", 0, floating(100)), 106);
        assertEquals(100.0, EvccApiChannel.scalar(Lynk08Vhal.CHARGE_TARGET_SOC, 1, 100), 0);
        EvccApiChannel.acceptRecord(dx11(null, Source.VHAL, Lynk08Vhal.ELECTRIC_RANGE,
                "SENSOR_TYPE_ENDURANCE_MILEAGE_EV", 0, floating(178)), 107);
        EvccApiChannel.acceptRecord(dx11(null, Source.APVP, 289407244, "ShowTypOfDTESet", 0, integer(1)), 108);
        assertEquals(1.0, CarSignals.get(CarSignals.Q.RANGE_MODE).v, 0);
        assertEquals(178.0, CarSignals.get(CarSignals.Q.RANGE_RATED).v, 0);
        EvccApiChannel.acceptRecord(dx11(null, Source.APVP, 289407244, "ShowTypOfDTESet", 0, integer(2)), 109);
        assertFalse(CarSignals.get(CarSignals.Q.RANGE_RATED).known());
    }

    private static Value integer(int n) {
        return numVal(ValueType.LONG, null, (long) n, null, null, true, Status.AVAILABLE);
    }

    private static EvccApiChannel.PropertyRow findRow(List<EvccApiChannel.PropertyRow> rows, String label) {
        for (EvccApiChannel.PropertyRow r : rows) if (label.equals(r.label)) return r;
        throw new AssertionError("Missing property row: " + label);
    }
}
