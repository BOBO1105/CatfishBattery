package com.catfish.battery;

import static org.junit.Assert.*;

import com.catfish.battery.EvccApiProtocol.PropertyDescriptor;
import com.catfish.battery.EvccApiProtocol.PropertyRecord;
import com.catfish.battery.EvccApiProtocol.PropertySelector;
import com.catfish.battery.EvccApiProtocol.Source;
import com.catfish.battery.EvccApiProtocol.SourceState;
import com.catfish.battery.EvccApiProtocol.Status;
import com.catfish.battery.EvccApiProtocol.Value;
import com.catfish.battery.EvccApiProtocol.ValueType;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Minimal anonymized samples from an owner-supplied Lynk & Co 10 EV (E371-A2 / DHU067L) EVCC diagnostic export
 * (2026-12-06). Offline protocol regression only (L2); raw diagnostic data stays outside git.
 */
public class Lynk10EvTest {
    private static final long NOW = System.currentTimeMillis();

    @Before public void start() {
        clean();
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_10_EV);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
    }

    @After public void clean() {
        EvccApiChannel.resetForTest();
        VehicleProfile.reset();
        PackEnergy.setLatest(null);
        PackEnergy.setHiResOdometerForTest(Double.NaN, 0);
        VhalStream.floats().clear();
        VhalStream.ints().clear();
        I18n.setZh(false);
    }

    private static PropertySelector selector(String source, String name) {
        return new PropertySelector(null, name, source, 0, null);
    }

    private static PropertyRecord record(String source, String name, String value, long canonicalId,
                                         PropertySelector requested) {
        PropertyDescriptor d = new PropertyDescriptor(source, canonicalId, "", Collections.emptyList(),
                "", name, "", "", "", 0, "", "FLOAT", "R", "", Collections.emptyList(), null, 1);
        Value v = new Value(ValueType.STRING, value, null, null, null, value, value, true, Status.AVAILABLE, NOW);
        return new PropertyRecord("", requested, source, d, v, Status.OK, "", Collections.emptyList());
    }

    private static void send(String source, String name, String value) {
        EvccApiChannel.acceptRecord(record(source, name, value, 123L, selector(source, name)), NOW);
    }

    @Test public void identifiesExactE371A2BuildOnly() {
        VehicleProfile.Identification exact = VehicleProfile.identify("E371-A2", "DHU067L", "999722");
        assertSame(VehicleProfile.Model.LYNK_10_EV, exact.model);
        assertEquals("Build.MODEL", exact.source);
        assertEquals(VehicleProfile.Model.LYNK_10_EV, VehicleProfile.detectModel("e371-a2", "DHU067L", null));
        // Unchecked E371 variants and bare DHU067L must stay generic.
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E371", "DHU067L", "999722"));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E371-A1", "DHU067L", "999722"));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E371-A3", "DHU067L", "999722"));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("", "DHU067L", "999722"));
        assertEquals("Lynk & Co 10 EV", VehicleProfile.Model.LYNK_10_EV.en);
        assertEquals("领克 10 EV", VehicleProfile.Model.LYNK_10_EV.zh);
    }

    @Test public void capabilitiesAndManualOverrideIsolation() {
        assertSame(VehicleProfile.Route.E245, VehicleProfile.route());
        assertTrue(VehicleProfile.usesE245Protocols());
        assertTrue(VehicleProfile.uses800vPackSignals());
        assertTrue(VehicleProfile.uses32960CellTelemetry());
        assertTrue(VehicleProfile.perfVehicleSpeedIsKmh());
        assertTrue(VehicleProfile.prefersElectricEnduranceRange());
        assertTrue(VehicleProfile.readsClimatePowerSignals());
        assertTrue(VehicleProfile.bmsSocIsDisplayedSoc());
        assertTrue(VehicleProfile.usesWhlMotSingleMotor());
        assertTrue(VehicleProfile.usesApvpChargeTargetFeedback());
        assertTrue(VehicleProfile.thermalPowerNotReported());
        assertTrue(VehicleProfile.hidesUnavailableReadings());
        assertTrue(VehicleProfile.showsCellsView());
        assertTrue(VehicleProfile.showsHealthPage());
        assertFalse(VehicleProfile.usesE245CanLayout());
        assertFalse(VehicleProfile.hasNativeCanStream());
        assertFalse(VehicleProfile.becmSohReadable());
        assertFalse(VehicleProfile.hasCombustionEngine());
        assertFalse(VehicleProfile.rangeRemainingIsCombined());
        assertFalse(VehicleProfile.lvSocNotReported());
        assertEquals("CNY", BatterySettings.defaultCurrency);
        // Switching away from detected E371-A2 stays UNMATCHED instead of reading halved HvBattUDc.
        VehicleProfile.setManual(VehicleProfile.Model.GALAXY_E5);
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.route());
        assertFalse(VehicleProfile.uses800vPackSignals());
        VehicleProfile.setManual(VehicleProfile.Model.LYNK_10_EV);
        assertSame(VehicleProfile.Route.E245, VehicleProfile.route());
        assertTrue(VehicleProfile.uses800vPackSignals());
    }

    @Test public void decodes240Cell4HeaderAnd32960StructsWithoutBreakingE245() {
        // Real anonymized PA_HvBattCellUIInfo_Res (24 B): frames=244, cells=240, 0x6648>>>3=3273 mV, 0x6650>>>3=3274 mV.
        int[] uiVal = {
                1, 112, 244, 109, 102, 72,
                1, 113, 244, 110, 102, 72,
                1, 114, 244, 111, 102, 72,
                1, 115, 244, 112, 102, 72
        };
        VehicleBatteryReader.DecodedCells d1 = VehicleBatteryReader.decodeCells4Header(uiVal);
        assertEquals(240, d1.cellCount);
        assertEquals(4, d1.cells.size());
        assertEquals(109, d1.cells.get(0).cell);
        assertEquals(3273, d1.cells.get(0).millivolts);
        assertEquals(112, d1.cells.get(3).cell);
        assertEquals(3273, d1.cells.get(3).millivolts);

        int[] uiPrev = {
                1, 109, 244, 106, 102, 80,
                1, 110, 244, 107, 102, 72,
                1, 111, 244, 108, 102, 72,
                0, 0, 0, 0, 0, 0
        };
        VehicleBatteryReader.DecodedCells dPrev = VehicleBatteryReader.decodeCells4Header(uiPrev);
        assertEquals(240, dPrev.cellCount);
        assertEquals(3, dPrev.cells.size());
        assertEquals(106, dPrev.cells.get(0).cell);
        assertEquals(3274, dPrev.cells.get(0).millivolts);

        // Real anonymized PA_HvBattCellUIInfo32960_Res (32 B): duplicates cell 111 in slots 3 & 4.
        int[] ui32960 = {
                255, 1, 112, 244, 0, 109, 12, 201,
                255, 1, 113, 244, 0, 110, 12, 201,
                255, 1, 114, 244, 0, 111, 12, 201,
                255, 1, 114, 244, 0, 111, 12, 201
        };
        VehicleBatteryReader.DecodedCells d32960 = VehicleBatteryReader.decodeCells32960(ui32960);
        assertEquals(240, d32960.cellCount);
        assertEquals(3, d32960.cells.size());
        assertEquals(109, d32960.cells.get(0).cell);
        assertEquals(3273, d32960.cells.get(0).millivolts);
        assertEquals(111, d32960.cells.get(2).cell);
        assertEquals(3273, d32960.cells.get(2).millivolts);

        // Zero-padded tail slot is ignored cleanly.
        int[] ui32960Prev = {
                255, 1, 109, 244, 0, 106, 12, 202,
                0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0
        };
        VehicleBatteryReader.DecodedCells d32960Prev = VehicleBatteryReader.decodeCells32960(ui32960Prev);
        assertEquals(240, d32960Prev.cellCount);
        assertEquals(1, d32960Prev.cells.size());
        assertEquals(106, d32960Prev.cells.get(0).cell);
        assertEquals(3274, d32960Prev.cells.get(0).millivolts);

        // E245 3-header decoder stays unchanged: frames=119 -> 116 cells, frame 3 -> cell 1.
        int[] e245 = { 1, 3, 119, 1, 102, 80 };
        VehicleBatteryReader.DecodedCells de = VehicleBatteryReader.decodeCells(e245);
        assertEquals(116, de.cellCount);
        assertEquals(1, de.cells.size());
        assertEquals(1, de.cells.get(0).cell);
        assertEquals(3274, de.cells.get(0).millivolts);
    }

    @Test public void decodes33Sensor32960TemperatureStruct() {
        int[] tVal = { 255, 1, 12, 36, 0, 10, 0, 60, 0, 0, 0, 0, 0, 0, 0, 0 };
        VehicleBatteryReader.DecodedCellTemps d1 = VehicleBatteryReader.decodeCellTemps32960(tVal);
        assertEquals(33, d1.sensorCount);
        assertEquals(1, d1.temps.size());
        assertEquals(10, d1.temps.get(0).sensor);
        assertEquals(20, d1.temps.get(0).tempC);

        int[] tPrev = { 255, 1, 11, 36, 0, 9, 0, 62, 0, 0, 0, 0, 0, 0, 0, 0 };
        VehicleBatteryReader.DecodedCellTemps d2 = VehicleBatteryReader.decodeCellTemps32960(tPrev);
        assertEquals(33, d2.sensorCount);
        assertEquals(1, d2.temps.size());
        assertEquals(9, d2.temps.get(0).sensor);
        assertEquals(22, d2.temps.get(0).tempC);
    }

    @Test public void evccSelectorsAreScopedUnderLimitAndRejectLegacyPoisonSignals() {
        List<PropertySelector> all = EvccApiChannel.buildSelectors(Collections.emptyList());
        assertTrue(all.size() > 40);
        assertTrue("Too many selectors: " + all.size(), all.size() <= EvccApiProtocol.MAX_PROPERTY_SUBSCRIPTIONS);
        for (PropertySelector s : all) {
            assertNull("Selector must not carry both id and name: " + s.name, s.id);
            assertFalse(s.name.isEmpty());
            assertTrue("Must be source-scoped: " + s.name,
                    Source.APVP.equals(s.source) || Source.VHAL.equals(s.source) || Source.CAN.equals(s.source));
            assertNotEquals("HvBattUDc", s.name);
            assertNotEquals("HvBattIDc1", s.name);
            assertNotEquals("HvBattCellTInfoHvBattSnsrT", s.name);
            assertNotEquals("HvBattVoltMaxSerlNr", s.name);
            assertNotEquals("PrpsnHvBattUsgOfChrgTarSOC", s.name);
        }
        // Source-state filtering keeps only active sources.
        List<PropertySelector> onlyApvp = EvccApiChannel.buildSelectors(Arrays.asList(
                new SourceState(Source.APVP, Status.AVAILABLE, "", 1, NOW),
                new SourceState(Source.VHAL, Status.UNAVAILABLE, "", 1, NOW),
                new SourceState(Source.CAN, Status.UNAVAILABLE, "", 1, NOW)));
        assertFalse(onlyApvp.isEmpty());
        for (PropertySelector s : onlyApvp) assertEquals(Source.APVP, s.source);

        // Legacy halved voltage (393 V), dead current (0 A), and shifted plain temp (-28 C) must be rejected.
        send(Source.APVP, "HvBattUDc", "393.0");
        send(Source.APVP, "HvBattIDc1", "0.0");
        send(Source.APVP, "HvBattCellTInfoHvBattTSnsrNr", "1");
        send(Source.APVP, "HvBattCellTInfoHvBattSnsrT", "-28");
        send(Source.APVP, "HvBattVoltMaxSerlNr", "1");
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000));
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_CURRENT_A, -1000, 1000));
        assertTrue(EvccApiChannel.cellTemps().isEmpty());
        assertNull(EvccApiChannel.scalar(306185663, 1, 260));

        // Real 800 V / 900 V / 32960 signals land cleanly.
        send(Source.APVP, "HvBattUDc800", "785.75");
        send(Source.APVP, "HvBattDCDispCurrNew", "3.0");
        send(Source.APVP, "WhlMotSysUDc900", "783.2");
        send(Source.APVP, "WhlMotSysIDc900", "2.0");
        send(Source.CAN, "ClimaPwrCns", "248");
        send(Source.CAN, "HvBattClimaPwr", "0");
        send(Source.APVP, "BookChrgnTarValFb", "100.0");
        send(Source.CAN, "CellUMaxId", "11");
        send(Source.APVP, "PA_HvBattCellUIInfo_Res",
                "availability=0, data=[1, 112, 244, 109, 102, 72, 1, 113, 244, 110, 102, 72, 1, 114, 244, 111, 102, 72, 1, 115, 244, 112, 102, 72], format=0, status=0");
        send(Source.APVP, "PA_HvBattCellTInfo32960_Res",
                "availability=0, data=[255, 1, 12, 36, 0, 10, 0, 60, 0, 0, 0, 0, 0, 0, 0, 0], format=0, status=0");
        assertEquals(785.75, EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000), 1e-6);
        assertEquals(3.0, EvccApiChannel.scalar(VehicleBatteryReader.BATT_CURRENT_A, -1000, 1000), 1e-6);
        assertEquals(783.2, EvccApiChannel.scalar(ApvpBatteryStream.WHL_MOT_V, 0, 1000), 1e-6);
        assertEquals(2.0, EvccApiChannel.scalar(ApvpBatteryStream.WHL_MOT_A, -1000, 1000), 1e-6);
        assertEquals(248.0, EvccApiChannel.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046), 1e-6);
        assertEquals(100.0, EvccApiChannel.scalar(ApvpBatteryStream.DX11_CHARGE_TARGET_FB, 1, 100), 1e-6);
        assertEquals(11.0, EvccApiChannel.scalar(306185663, 1, 260), 1e-6);
        assertEquals(240, VehicleProfile.seenCells());
        assertEquals(4, EvccApiChannel.cells().size());
        assertEquals(33, VehicleProfile.sensorCount());
        assertEquals(1, EvccApiChannel.cellTemps().size());
        assertEquals(20, EvccApiChannel.cellTemps().get(0).tempC);
    }

    @Test public void carSignalsResolvesKmhSpeedDirectSocAndBmsEnergyWindow() {
        // PERF_VEHICLE_SPEED is already km/h on E371-A2 (5.00 -> 5.0 km/h, not 18.0 km/h).
        send(Source.VHAL, "PERF_VEHICLE_SPEED", "5.00");
        assertEquals(5.0, CarSignals.value(CarSignals.Q.SPEED), 1e-6);

        // Native VHAL fallback also treats PERF_VEHICLE_SPEED as km/h while VehSpdLgtA stays m/s * 3.6.
        EvccApiChannel.resetForTest();
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        send(Source.APVP, "VehSpdLgtA", "1.25");
        assertEquals(4.5, CarSignals.value(CarSignals.Q.SPEED), 1e-6);

        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.NATIVE, EvccApiChannel.State.DISABLED);
        VhalStream.floats().put(CarSignals.PERF_VEHICLE_SPEED, 4.0f);
        assertEquals(4.0, CarSignals.value(CarSignals.Q.SPEED), 1e-6);
        VhalStream.floats().put(CarSignals.E371_EV_BATTERY_PERCENTAGE, 36.0f);
        assertEquals(36.0, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 1e-6);
        VhalStream.floats().put(CarSignals.E371_CHARGING_ENDURANCE_MILEAGE, 669.0f);
        assertEquals(669.0, CarSignals.value(CarSignals.Q.FULL_RANGE), 1e-6);

        // BMS SOC maps directly despite 2..100 window (35.95 %, not 34.64 %).
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        send(Source.CAN, "HvBattSocLimMin", "2");
        send(Source.CAN, "HvBattSocLimMax", "100");
        send(Source.APVP, "HvBattSoc", "35.95");
        assertEquals(35.95, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 1e-6);

        // BMS usable window: 30,080 + 64,100 = 94,180 Wh.
        send(Source.CAN, "HvBattEgyAvlDcha1", "30080");
        send(Source.CAN, "HvBattEgyAvlChrg1", "64100");
        send(Source.CAN, "HvBattEgyCdn", "100");
        assertEquals(30080.0, CarSignals.value(CarSignals.Q.ENERGY_LEFT), 1e-6);
        assertEquals(94180.0, CarSignals.value(CarSignals.Q.USABLE), 1e-6);
        assertEquals(94180, VehicleProfile.usableWh());
        assertEquals(100.0, EvccApiChannel.bmsSohPct(), 1e-6);
    }

    @Test public void apvpPlanIsolates800vNamesAndRefusesNullTable() {
        ApvpBatteryStream.Plan empty = ApvpBatteryStream.planE371(null);
        assertEquals(0, empty.resolved);

        Map<String, Integer> table = new HashMap<>();
        table.put("HvBattUDc", 0x12600001);
        table.put("HvBattIDc1", 0x12600002);
        table.put("HvBattUDc800", 0x12600905);
        table.put("HvBattDCDispCurrNew", 0x126009A1);
        table.put("WhlMotSysUDc900", 0x126009C5);
        table.put("WhlMotSysIDc900", 0x126009C6);
        table.put("PA_HvBattCellUIInfo_Res", 0x12700FD1);
        table.put("PA_HvBattCellTInfo32960_Res", 0x12700FCF);
        table.put("BookChrgnTarValFb", 0x126002BA);
        table.put("DstEstimdToEmptyForDrvgElecPredTyp2", 0x12400583);
        table.put("HvBattCellTInfoHvBattSnsrT", 0x12600099);
        table.put("HvBattVoltMaxSerlNr", 0x12400099);
        table.put("PrpsnHvBattUsgOfChrgTarSOC", 0x12400098);

        ApvpBatteryStream.Plan plan = ApvpBatteryStream.planE371(table);
        assertTrue(plan.e371);
        List<String> subscribed = Arrays.asList(plan.names);
        assertTrue(subscribed.contains("HvBattUDc800"));
        assertTrue(subscribed.contains("HvBattDCDispCurrNew"));
        assertTrue(subscribed.contains("WhlMotSysUDc900"));
        assertTrue(subscribed.contains("WhlMotSysIDc900"));
        assertTrue(subscribed.contains("PA_HvBattCellUIInfo_Res"));
        assertTrue(subscribed.contains("PA_HvBattCellTInfo32960_Res"));
        assertTrue(subscribed.contains("BookChrgnTarValFb"));
        assertTrue(subscribed.contains("DstEstimdToEmptyForDrvgElecPredTyp2"));
        assertFalse(subscribed.contains("HvBattUDc"));
        assertFalse(subscribed.contains("HvBattIDc1"));
        assertFalse(subscribed.contains("HvBattCellTInfoHvBattSnsrT"));
        assertFalse(subscribed.contains("HvBattVoltMaxSerlNr"));
        assertFalse(subscribed.contains("PrpsnHvBattUsgOfChrgTarSOC"));
    }

    @Test public void cellsGridAndSchematicAdaptTo240CellsAnd33Sensors() throws Exception {
        assertArrayEquals(new int[] { 3, 10 }, CellsView.moduleGrid(30));
        assertArrayEquals(new int[] { 3, 12 }, CellsView.moduleGrid(34));
        assertArrayEquals(new int[] { 5, 12 }, CellsView.moduleGrid(60));
        assertArrayEquals(new int[] { 1, 12 }, CellsView.sensorGrid(12));
        assertArrayEquals(new int[] { 2, 17 }, CellsView.sensorGrid(33));

        // Before cell count is seen, 785.75 V shows "800 V".
        JSONObject preCells = new JSONObject("{\"streamConnected\":true,\"battVoltageV\":785.75,\"expectedCellTempCount\":33}");
        SchematicData before = new SchematicData(preCells);
        assertEquals("800 V", before.packTag);
        assertFalse(before.namedSensors);

        // Once 240 cells & 33 sensors are seen, CellsModel builds 4x60 modules and S1..S33 without EX5 place names.
        JSONObject with240 = new JSONObject("{\"streamConnected\":true,\"battVoltageV\":785.75,"
                + "\"expectedCellCount\":240,\"expectedCellTempCount\":33,"
                + "\"vehicle\":{\"seenCells\":240,\"cells\":240,\"sensors\":33},"
                + "\"cells\":[{\"cell\":109,\"millivolts\":3273}],"
                + "\"cellTemps\":[{\"sensor\":10,\"tempC\":20},{\"sensor\":33,\"tempC\":22}]}");
        SchematicData afterEn = new SchematicData(with240);
        assertTrue(afterEn.packTag.contains("240 cells"));
        assertEquals(33, afterEn.hotSensor);
        assertEquals(10, afterEn.coolSensor);
        I18n.setZh(true);
        assertTrue(new SchematicData(with240).packTag.contains("240 串"));

        CellsModel cm = CellsModel.from(with240);
        assertEquals(4, cm.modules.size());
        for (CellsModel.Module m : cm.modules) assertEquals(60, m.tiles.size());
        assertEquals(33, cm.sensors.size());
        assertEquals("S1", cm.sensors.get(0).label);
        assertEquals("S33", cm.sensors.get(32).label);
        assertEquals("22 °C", cm.sensors.get(32).text);
    }
}
