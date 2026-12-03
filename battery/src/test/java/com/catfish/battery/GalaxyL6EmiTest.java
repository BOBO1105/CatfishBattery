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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Minimal non-identifying samples from the owner's FS12-A1 diagnostic (2026-12-02).
 * The original dump / screenshot / APK stay outside git. This is offline protocol evidence, not a car test. */
public class GalaxyL6EmiTest {
    private static final long NOW = System.currentTimeMillis();

    @Before public void start() {
        clean();
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_L6_EMI);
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

    private static PropertySelector selector(String source, String name, int area) {
        String reference = Source.CAN.equals(source) ? CapiHybridSignals.CAN_REFERENCES.get(name) : null;
        return new PropertySelector(null, reference == null ? name : reference, source, area, null);
    }

    private static PropertyRecord record(PropertySelector requested, String source, String name, int area,
                                         String value, boolean initialized, long generation) {
        String reference = Source.CAN.equals(source) ? CapiHybridSignals.CAN_REFERENCES.get(name) : null;
        return recordWithReference(requested, source, name, area, value, initialized, generation, reference);
    }

    private static PropertyRecord recordWithReference(PropertySelector requested, String source, String name, int area,
                                                      String value, boolean initialized, long generation, String reference) {
        PropertyDescriptor d = new PropertyDescriptor(source, 123L, "", reference == null ? Collections.emptyList()
                : Collections.singletonList(reference), "", name,
                "", "", "", area, "", "FLOAT", "R", "", Collections.emptyList(), null, generation);
        Value v = new Value(ValueType.STRING, value, null, null, null, value, value, initialized,
                initialized ? Status.AVAILABLE : Status.PENDING, NOW);
        return new PropertyRecord("", requested, source, d, v, Status.OK, "", Collections.emptyList());
    }

    private static void send(String source, String name, int area, String value) {
        EvccApiChannel.acceptRecord(record(selector(source, name, area), source, name, area, value, true, 1), NOW);
    }

    private static double scalar(int key) {
        Double n = EvccApiChannel.scalar(key, -1e9, 1e9);
        assertNotNull("missing canonical key " + key, n);
        return n;
    }

    @Test public void identityDoesNotRenameTheP145FamilyOrGuessOtherFs12Builds() {
        assertEquals(VehicleProfile.Model.GALAXY_L6_EMI, VehicleProfile.detectModel("FS12-A1", "IHU040G", null));
        assertEquals(VehicleProfile.Model.GALAXY_L6_EMI, VehicleProfile.detectModel(" fs12-a1 ", "", "999722"));
        assertEquals(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("FS12", "IHU040G", null));
        assertEquals(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("FS12-A2", "IHU040G", null));
        assertNull(VehiclePlatform.of("IHU040G"));
        assertEquals(VehicleProfile.Model.EX5_EMI, VehicleProfile.detectModel("Geely EX5", "antora1000_p145", null));
        assertEquals(VehicleProfile.Model.STARSHIP_7, VehicleProfile.detectModel("P145-A1-E04", "DHU650G", null));
        assertEquals("银河 L6 EM-i", VehicleProfile.displayTitle(VehicleProfile.Model.GALAXY_L6_EMI, "", "", true));
        assertTrue(VehicleProfile.showsPackSchematic());
        assertTrue(VehicleProfile.showsCellsView());
        assertTrue(VehicleProfile.showsHealthPage());
        assertTrue(VehicleProfile.hasCombustionEngine());
        assertTrue(VehicleProfile.rangeRemainingIsCombined());
        assertFalse(VehicleProfile.lvSocNotReported());
        assertTrue(VehicleProfile.usesEnergyDistributionThermalLoads());
        assertFalse(VehicleProfile.thermalPowerNotReported());
        assertFalse(VehicleProfile.becmSohReadable());
        assertTrue(VehicleProfile.hasNativeCanStream());
        assertFalse(VehicleProfile.usesE245CanLayout());
        assertEquals("CNY", BatterySettings.defaultCurrency);
        assertTrue(Double.isNaN(VehicleProfile.capacityAh()));
        assertEquals(0, VehicleProfile.seenCells());
        VehicleProfile.setManual(VehicleProfile.Model.EX5_EMI);
        assertEquals(VehicleProfile.Route.UNMATCHED, VehicleProfile.route());
        assertFalse(VehicleProfile.becmSohReadable());
    }

    @Test public void subscriptionsAreScopedBoundedAndFollowAvailableSources() {
        List<PropertySelector> all = EvccApiChannel.buildSelectors(Collections.emptyList());
        assertTrue(all.size() <= EvccApiProtocol.MAX_PROPERTY_SUBSCRIPTIONS);
        assertEquals(all.size(), new HashSet<>(all).size());
        for (PropertySelector s : all) {
            assertNotEquals(Source.AUTO, s.source);
            assertNotNull(s.areaId);
            assertNull(s.id); // stable source names, not another firmware's numeric property IDs
            assertNotEquals("EV_BATTERY_LEVEL", s.name);
            assertNotEquals("INFO_EV_BATTERY_CAPACITY", s.name);
            if (Source.CAN.equals(s.source)) assertTrue(s.name.startsWith("can:bus"));
        }
        assertTrue(all.contains(selector(Source.ADAPT_API, "TYPE_FUEL_PERCENTAGE", 1)));
        assertFalse(all.contains(selector(Source.ADAPT_API, "TYPE_FUEL_PERCENTAGE", 0)));
        assertTrue(all.contains(selector(Source.APVP, "AcEgyDistbn", 0)));
        assertTrue(all.contains(selector(Source.CAN, "AcEgyDistbn", 0)));
        assertTrue(all.contains(selector(Source.APVP, "ThmEgyDistbn", 0)));
        assertTrue(all.contains(selector(Source.CAN, "ThmEgyDistbn", 0)));
        assertEquals("can:bus1:0x2558f67b/0", selector(Source.CAN, "AcEgyDistbn", 0).name);
        assertEquals("can:bus1:0x2d5f4d6f/0", selector(Source.CAN, "ThmEgyDistbn", 0).name);
        assertEquals("can:bus1:0x770d3b92/0", selector(Source.CAN, "ElecMot2UDc", 0).name);
        assertEquals("can:bus1:0x265303e/0", selector(Source.CAN, "ElecMot2IDc", 0).name);
        assertTrue(all.contains(selector(Source.CAN, "ElecMot2UDc", 0)));
        assertTrue(all.contains(selector(Source.CAN, "ElecMot2IDc", 0)));
        assertFalse(VehicleProfile.hasNativeVhalStream());
        assertTrue(VehicleProfile.hasNativeGrpcStreams());
        assertTrue(VehicleProfile.usesElecMot2DualMotor());
        assertFalse(all.contains(selector(Source.APVP, "HvCabinThermPwrCns", 0)));
        assertFalse(all.contains(selector(Source.APVP, "HvBattThermPwrCns", 0)));
        List<PropertySelector> onlyApvp = EvccApiChannel.buildSelectors(Arrays.asList(
                new SourceState(Source.APVP, Status.AVAILABLE, "", 1, NOW),
                new SourceState(Source.CAN, Status.UNAVAILABLE, "", 1, NOW)));
        assertFalse(onlyApvp.isEmpty());
        for (PropertySelector s : onlyApvp) assertEquals(Source.APVP, s.source);
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertFalse(EvccApiChannel.buildSelectors(Collections.emptyList())
                .contains(selector(Source.ADAPT_API, "TYPE_FUEL_PERCENTAGE", 1)));
    }

    @Test public void batteryEnergyAndClusterSocNeverUseTheCapiPlaceholdersOrWrongSocWindow() {
        send(Source.CAPI, "EV_BATTERY_LEVEL", 0, "150000");
        VhalStream.floats().put(CarSignals.EV_BATTERY_LEVEL, 150000f);
        assertFalse(CarSignals.get(CarSignals.Q.ENERGY_LEFT).known());
        send(Source.CAN, "HvBattEgyAvlDcha1", 0, "8300");
        send(Source.CAN, "HvBattEgyAvlChrg1", 0, "9220");
        send(Source.CAN, "HvBattEgyCdn", 0, "95");
        send(Source.CAN, "HvBattCap", 0, "61");
        send(Source.CAN, "HvBattSocLimMin", 0, "3");
        send(Source.CAN, "HvBattSocLimMax", 0, "100");
        send(Source.APVP, "HvBattSoc", 0, "47.4");
        // No explicit cluster reading yet: don't invent 45.8 % from the CAN SOC limits.
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        send(Source.ADAPT_API, "TYPE_EV_BATTERY_PERCENTAGE", 0, "47");
        assertEquals(47, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        assertEquals(47.4, CarSignals.value(CarSignals.Q.SOC_BMS), 1e-6);
        assertEquals(8300, CarSignals.value(CarSignals.Q.ENERGY_LEFT), 0);
        assertEquals(17520, CarSignals.value(CarSignals.Q.USABLE), 0);
        assertEquals(17520, VehicleProfile.usableWh());
        assertEquals(61, VehicleProfile.capacityAh(), 0);
        assertEquals(95, EvccApiChannel.bmsEnergyReading(NOW).sohPct, 0);
        assertTrue(CarSignals.get(CarSignals.Q.ENERGY_LEFT).source.contains("CAN"));
    }

    @Test public void electricFuelAndCombinedRangesRemainSeparateAndTheEngineIsReadFromCan() {
        send(Source.CAPI, "RANGE_REMAINING", 0, "801");
        send(Source.ADAPT_API, "SENSOR_TYPE_ENDURANCE_MILEAGE_EV", 0, "58");
        send(Source.ADAPT_API, "SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL", 0, "743");
        send(Source.ADAPT_API, "TYPE_FUEL_PERCENTAGE", 1, "44");
        send(Source.CAN, "EngNSafeEngN", 0, "0");
        assertEquals(58, scalar(VehicleBatteryReader.EV_RANGE_KM), 0);
        assertEquals(743, scalar(VehicleBatteryReader.FUEL_RANGE_KM), 0);
        assertEquals(801, scalar(VehicleBatteryReader.RANGE_KM), 0);
        assertEquals(44, scalar(VehicleBatteryReader.FUEL_PERCENT), 0);
        assertEquals(0, scalar(ApvpBatteryStream.DX11_ENGINE_RPM), 0);
        send(Source.CAN, "EngNSafeEngN", 0, "1600"); // synthetic running-engine edge case
        assertEquals(1600, scalar(ApvpBatteryStream.DX11_ENGINE_RPM), 0);
        assertNull(EvccApiChannel.scalar(ApvpBatteryStream.WHL_MOT_A, -1000, 1000));
    }

    @Test public void sameNamesFromOtherSourcesAreasOrOldGenerationsCannotSeedTheCache() {
        PropertySelector fuel = selector(Source.ADAPT_API, "TYPE_FUEL_PERCENTAGE", 1);
        EvccApiChannel.acceptRecord(record(fuel, Source.ADAPT_API, fuel.name, 0, "99", true, 1), NOW);
        EvccApiChannel.acceptRecord(record(fuel, Source.CAPI, fuel.name, 1, "99", true, 1), NOW);
        EvccApiChannel.acceptRecord(record(PropertySelector.byName(fuel.name), Source.ADAPT_API, fuel.name, 1, "99", true, 1), NOW);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.FUEL_PERCENT, 0, 100));
        EvccApiChannel.acceptRecord(record(null, Source.ADAPT_API, fuel.name, 1, "44", true, 1), NOW);
        assertEquals(44, scalar(VehicleBatteryReader.FUEL_PERCENT), 0);
        EvccApiChannel.handleSourceState(0, new SourceState(Source.ADAPT_API, Status.AVAILABLE, "", 2, NOW));
        EvccApiChannel.acceptRecord(record(fuel, Source.ADAPT_API, fuel.name, 1, "99", true, 1), NOW);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.FUEL_PERCENT, 0, 100));
    }

    @Test public void aPendingApvpSignalFallsBackToCanWithoutLosingOtherSignals() {
        send(Source.APVP, "HvBattUDc", 0, "328.0");
        send(Source.CAN, "HvBattUDc", 0, "327.75"); // synthetic disagreement exercises preference
        send(Source.APVP, "HvBattIDc1", 0, "1.5999756");
        assertEquals(328, scalar(VehicleBatteryReader.BATT_VOLTAGE_V), 0);
        PropertySelector voltage = selector(Source.APVP, "HvBattUDc", 0);
        EvccApiChannel.acceptRecord(record(voltage, Source.APVP, voltage.name, 0, "0", false, 1), NOW);
        assertEquals(327.75, scalar(VehicleBatteryReader.BATT_VOLTAGE_V), 0);
        assertEquals(1.5999756, scalar(VehicleBatteryReader.BATT_CURRENT_A), 1e-6);
        send(Source.APVP, "DispHvBattLvlOfChrg", 0, "47.0");
        send(Source.APVP, "DstEstimdToEmptyForDrvgElecIndcdDstToEmpty", 0, "58");
        assertEquals(47, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        assertEquals(58, scalar(VehicleBatteryReader.EV_RANGE_KM), 0);
    }

    @Test public void canUsesTheExactBusAndSignalAndClearsValuesWhenTheCatalogLosesThem() {
        PropertySelector selected = selector(Source.CAN, "HvBattUDc", 0);
        assertEquals("can:bus2:0x18e1cd6c/0", selected.name);
        // Bare names are ambiguous in the supplied catalog, even within CAN.
        PropertySelector bare = new PropertySelector(null, "HvBattUDc", Source.CAN, 0, null);
        EvccApiChannel.acceptRecord(record(bare, Source.CAN, "HvBattUDc", 0, "328", true, 1), NOW);
        // Neither a different bus nor a mismatching descriptor name may seed this value.
        EvccApiChannel.acceptRecord(recordWithReference(null, Source.CAN, "HvBattUDc", 0, "999", true, 1,
                "can:bus1:0x18e1cd6c/0"), NOW);
        EvccApiChannel.acceptRecord(recordWithReference(selected, Source.CAN, "EngNSafeEngN", 0, "999", true, 1,
                selected.name), NOW);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000));
        // Subscription callbacks can legitimately omit the original requested selector.
        EvccApiChannel.acceptRecord(record(null, Source.CAN, "HvBattUDc", 0, "328", true, 1), NOW);
        assertEquals(328, scalar(VehicleBatteryReader.BATT_VOLTAGE_V), 0);
        EvccApiChannel.acceptRecord(new PropertyRecord("", selected, Source.CAN, null, null,
                Status.NOT_FOUND, "Signal removed", Collections.emptyList()), NOW);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000));
        PropertyRecord good = record(selected, Source.CAN, "HvBattUDc", 0, "328", true, 1);
        EvccApiChannel.acceptRecord(new PropertyRecord("", selected, Source.CAN, null, good.value,
                Status.OK, "", Collections.emptyList()), NOW);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000));
    }

    @Test public void theActualPaddedCellPayloadReportsItsOwnCountAndSensorMuxIsNotHardcoded() {
        send(Source.APVP, "PA_HvBattCellUIInfo_Res", 0,
                "availability=0, data=[0, 0, 0, 0, 1, 78, 103, 76, 102, -120, 1, 79, 103, 77, 102, -112, 1, 80, 103, 78, 102, -112, 0, 0, 0, 0, 0, 0], format=0, status=0");
        assertEquals(100, VehicleProfile.seenCells());
        assertEquals(3, EvccApiChannel.cells().size()); // one snapshot contains only 3 of 100 cells
        assertEquals(76, EvccApiChannel.cells().get(0).cell);
        assertEquals(3281, EvccApiChannel.cells().get(0).millivolts);
        send(Source.APVP, "HvBattCellTNr", 0, "14");
        send(Source.APVP, "HvBattCellTInfoHvBattTSnsrNr", 0, "5");
        send(Source.APVP, "HvBattCellTInfoHvBattSnsrT", 0, "29");
        assertEquals(14, VehicleProfile.sensorCount());
        assertEquals(1, EvccApiChannel.cellTemps().size());
        send(Source.CAN, "HvBattTMax", 0, "29.9");
        send(Source.CAN, "HvBattTMin", 0, "29.1");
        send(Source.CAN, "HvBattTAvg", 0, "29.5");
        assertEquals(29.9, scalar(VehicleBatteryReader.HV_TEMP_MAX_C), 1e-6);
        assertEquals(29.1, scalar(VehicleBatteryReader.HV_TEMP_MIN_C), 1e-6);
        assertEquals(29.5, scalar(VehicleBatteryReader.HV_TEMP_AVG_C), 1e-6);
        assertArrayEquals(new int[]{25, 25, 25, 25}, VehicleProfile.modules(VehicleProfile.seenCells()));
    }

    @Test public void nativeFallbackRequiresTheCarsOwnApvpTableAndDoesNotReadE245CanFrames() {
        Map<String, Integer> table = new HashMap<>();
        table.put("HvBattUDc", 0x12600497);
        table.put("HvBattIDc1", 0x12600496);
        table.put("DispHvBattLvlOfChrg", 0x12600438);
        table.put("DstEstimdToEmptyForDrvgElecIndcdDstToEmpty", 0x12400454);
        table.put("PA_HvBattCellUIInfo_Res", 0x12700949);
        table.put("PrpsnHvBattUsgOfChrgTarSOC", 0x11600028);
        ApvpBatteryStream.Plan plan = ApvpBatteryStream.plan(table, false, true);
        assertEquals(6, plan.resolved);
        for (int i = 0; i < plan.ids.length; i++) if (plan.names[i] != null)
            assertEquals(table.get(plan.names[i]).intValue(), plan.ids[i]);
        assertEquals(0, ApvpBatteryStream.plan(null, false, true).resolved);
        PackEnergy.setLatest(new PackEnergy.Reading(99999, 99999, 50, NOW));
        PackEnergy.setHiResOdometerForTest(12345.6, NOW);
        assertNull(PackEnergy.nativeLatest());
        assertTrue(Double.isNaN(PackEnergy.odometerHiResKm(NOW)));
        assertNull(PackEnergy.decode(new CanSpiDecoder.Snapshot(NOW, Collections.emptyList()), NOW));
    }

    @Test public void movementUsesTheNamedApvpMetresPerSecondSignalNotAnAssumedCapiUnit() {
        send(Source.APVP, "VehSpdLgtA", 0, "10"); // synthetic 10 m/s, exact same APVP physical unit as E245
        send(Source.CAPI, "PERF_VEHICLE_SPEED", 0, "36");
        send(Source.CAPI, "CURRENT_GEAR", 0, "8");
        assertEquals(36, CarSignals.value(CarSignals.Q.SPEED), 1e-6);
        assertEquals(8, CarSignals.value(CarSignals.Q.GEAR), 0);
        send(Source.APVP, "BkpOfDstTrvldHiResl", 0, "12345.6"); // synthetic; never commit the owner's odometer
        assertEquals(12345.6, CarSignals.value(CarSignals.Q.ODOMETER), 1e-6);
    }

    @Test public void holdSocIsNotAPlugChargeTargetAndInvalidEtaIsNotThirtyFourHours() {
        send(Source.ADAPT_API, "HYBRID_FUNC_BATTERY_SOC", 0, "30");
        send(Source.APVP, "PrpsnHvBattUsgOfChrgTarSOC", 0, "30.0");
        assertEquals(30, scalar(CapiHybridSignals.HOLD_SOC), 0);
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.CHARGE_TARGET, 0, 100));
        send(Source.APVP, "HvBattChrgnTiEstimd", 0, "2047");
        send(Source.CAN, "HvBattChrgnTiEstimd", 0, "2047");
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.CHARGE_ETA, 0, 3000));
        send(Source.APVP, "HvBattChrgnTiEstimd", 0, "36"); // synthetic active-charge value
        assertEquals(36, scalar(CapiHybridSignals.CHARGE_ETA), 0);
        send(Source.APVP, "HvBattChrgnTiEstimd", 0, "2047");
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.CHARGE_ETA, 0, 3000));
        assertFalse(CapiHybridSignals.valid(CapiHybridSignals.CHARGE_ETA, -1));
        assertFalse(CapiHybridSignals.valid(VehicleBatteryReader.DCDC_ACTIVE, 255));
        assertFalse(CapiHybridSignals.valid(VehicleBatteryReader.DC_CHARGE_STATE, 255));
        assertTrue(CapiHybridSignals.valid(VehicleBatteryReader.DC_CHARGE_STATE, 12));
        assertTrue(CapiHybridSignals.valid(VehicleBatteryReader.DC_CHARGE_STATE, 13));
        assertFalse(CapiHybridSignals.valid(306185797, 11));
        assertFalse(CapiHybridSignals.valid(ApvpBatteryStream.SENSOR_COUNT, 14.5));
    }

    @Test public void staleAdaptChargeValuesAndLowVoltageCapacityCannotBecomeLiveHvTelemetry() {
        send(Source.ADAPT_API, "CHARGE_FUNC_CHARGING_WORK_CURRENT", 0, "30.5");
        send(Source.ADAPT_API, "CHARGE_FUNC_CHARGING_WORK_VOLTAGE", 0, "211.25");
        send(Source.APVP, "OnBdChrgrIAct", 0, "0");
        send(Source.APVP, "OnBdChrgrUAct", 0, "0");
        send(Source.APVP, "OnBdChrgrSt", 0, "10 (Shutdown)");
        assertEquals(0, scalar(308282950), 0);
        assertEquals(0, scalar(308282952), 0);
        assertEquals(10, scalar(306185799), 0);
        send(Source.APVP, "BattCpEstimdRaw", 0, "32");
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_CAP_ESTIMD, 0, 100));
        send(Source.CAN, "HvBattEgyCdn", 0, "95");
        assertEquals(95, EvccApiChannel.bmsSohPct(), 0);
        assertTrue(Double.isNaN(SchematicReadings.motorPower(0, Double.NaN)));
        assertTrue(Double.isNaN(SchematicReadings.motorPower(Double.NaN, 1000)));
        assertEquals(700, SchematicReadings.motorPower(-300, 1000), 0);
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertEquals(0, SchematicReadings.motorPower(0, Double.NaN), 0);
    }

    @Test public void engineGenerationIsNotLabelledAsRegenerativeBraking() {
        assertEquals("IN", SchematicReadings.unpluggedInputState(Double.NaN));
        assertEquals("IN", SchematicReadings.unpluggedInputState(1600));
        assertEquals("Regen", SchematicReadings.unpluggedInputState(0));
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertEquals("Regen", SchematicReadings.unpluggedInputState(Double.NaN));
    }

    @Test public void connectionDiagnosticsKeepTheActualSourceAndTheHoldTargetSeparate() {
        send(Source.ADAPT_API, "TYPE_EV_BATTERY_PERCENTAGE", 0, "47");
        send(Source.ADAPT_API, "HYBRID_FUNC_BATTERY_SOC", 0, "30");
        send(Source.APVP, "IsgIDc", 0, "7.5");
        send(Source.CAN, "ElecMot2UDc", 0, "332.25");
        send(Source.CAN, "ElecMot2IDc", 0, "0");
        send(Source.CAN, "HvBattEgyAvlDcha1", 0, "8300");
        List<EvccApiChannel.PropertyRow> rows = EvccApiChannel.statusSnapshot().properties;
        for (String label : Arrays.asList("Car SOC", "Hybrid hold target SOC", "Traction motor current", "Generator voltage", "Generator current", "Energy left")) {
            EvccApiChannel.PropertyRow row = rows.stream().filter(r -> label.equals(r.label)).findFirst().orElse(null);
            assertNotNull(label, row);
            assertEquals(EvccApiChannel.Route.EVCC, row.route);
            assertFalse(row.sourceDetail.contains("VHAL"));
            if (label.equals("Car SOC")) assertEquals("47 %", row.valueText);
            if (label.equals("Hybrid hold target SOC")) assertEquals("30 %", row.valueText);
            if (label.equals("Traction motor current")) assertEquals("7.5 A", row.valueText);
            if (label.equals("Generator voltage")) assertEquals("332.3 V", row.valueText);
            if (label.equals("Generator current")) assertEquals("0.0 A", row.valueText);
        }
        assertFalse(rows.stream().anyMatch(r -> "Motor current".equals(r.label)));
    }

    @Test public void elecMot2AndIsgCompleteDualMotorLoadsAndRejectSentinels() throws Exception {
        send(Source.CAN, "ElecMot2UDc", 0, "333.25");
        send(Source.CAN, "ElecMot2IDc", 0, "-7.9");
        assertEquals(333.25, scalar(ApvpBatteryStream.WHL_MOT_V), 0);
        assertEquals(-7.9, scalar(ApvpBatteryStream.WHL_MOT_A), 0);
        // All-ones sentinels (0x7ff = 511.75 V, 0x3fff = 819.5 A) are rejected.
        send(Source.CAN, "ElecMot2UDc", 0, "511.75");
        send(Source.CAN, "ElecMot2IDc", 0, "819.5");
        assertNull(EvccApiChannel.scalar(ApvpBatteryStream.WHL_MOT_V, 0, 1000));
        assertNull(EvccApiChannel.scalar(ApvpBatteryStream.WHL_MOT_A, -1000, 1000));
        // Live FS12-A1 drive balance: pack 6440 W = Isg (P3) 5726 W + ElecMot2 (P1) 0 W + cabin 220 W + DCDC 420 W + other 74 W.
        org.json.JSONObject drive = new org.json.JSONObject("""
                {"streamConnected":true,"soc":81,"battVoltageV":331.0,"battCurrentA":19.456,
                 "dcdcW":420,"dcdcOn":true,"isgVoltageV":331.0,"isgCurrentA":17.3,
                 "cabinThermW":220,"battThermW":0,
                 "hybrid":{"engineRpm":0,"hybridHoldSoc":30},
                 "flow":{"whlMotV":331.75,"whlMotA":0,"whlMotW":0}}
                """);
        SchematicData view = new SchematicData(drive);
        assertEquals("5.7 kW", view.loadPower[0]);
        assertEquals("220 W", view.loadPower[1]);
        assertEquals("0 W", view.loadPower[2]);
        assertEquals("74 W", view.loadPower[3]);
        List<DataSheet.Row> rows = DataSheet.rows(drive, false);
        assertTrue(rows.stream().anyMatch(r -> "Motor".equals(r.item) && "5726 W".equals(r.value)
                && r.source.contains("ElecMot2UDc × ElecMot2IDc")));
        assertTrue(rows.stream().anyMatch(r -> "P3 traction motor".equals(r.item) && r.value.contains("17.3 A")
                && r.source.contains("IsgUDc / IsgIDc")));
        assertTrue(rows.stream().anyMatch(r -> "P1 ISG motor".equals(r.item) && r.value.contains("0.0 A")
                && r.source.contains("ElecMot2UDc / ElecMot2IDc")));
    }

    @Test public void acCoolingEnergyDistributionWorksViaApvpAndCanWhileClimaPwrCnsStaysSeparate() throws Exception {
        send(Source.APVP, "AcEgyDistbn", 0, "180");
        send(Source.CAN, "AcEgyDistbn", 0, "300");
        send(Source.APVP, "ThmEgyDistbn", 0, "0");
        send(Source.CAN, "ClimaPwrCns", 0, "185");
        assertEquals(180, scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W), 0);
        assertEquals(0, scalar(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W), 0);
        assertEquals(185, scalar(CapiHybridSignals.CLIMATE_POWER_W), 0);
        // Pending APVP falls back to exact CAN reference; wrong bus and raw 1023 sentinel are rejected.
        PropertySelector apvpAc = selector(Source.APVP, "AcEgyDistbn", 0);
        EvccApiChannel.acceptRecord(record(apvpAc, Source.APVP, "AcEgyDistbn", 0, "0", false, 1), NOW);
        assertEquals(300, scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W), 0);
        EvccApiChannel.acceptRecord(recordWithReference(null, Source.CAN, "AcEgyDistbn", 0, "600", true, 1,
                "can:bus2:0x2558f67b/0"), NOW);
        assertEquals(300, scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W), 0);
        send(Source.CAN, "AcEgyDistbn", 0, "20460");
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 0, 20440));
        List<DataSheet.Row> rows = DataSheet.rows(new org.json.JSONObject().put("cabinThermW", 180).put("battThermW", 0), false);
        assertTrue(rows.stream().anyMatch(r -> "Cabin climate".equals(r.item) && "180 W".equals(r.value) && "AcEgyDistbn".equals(r.source)));
        assertTrue(rows.stream().anyMatch(r -> "Battery thermal".equals(r.item) && "0 W".equals(r.value) && "ThmEgyDistbn".equals(r.source)));
    }

    @Test public void snapshotProjectionDoesNotInventTractionLoadsOrPlugCharging() throws Exception {
        // Offline projection of the supplied stationary snapshot, not a live vehicle or a filled-out cell fixture.
        org.json.JSONObject data = new org.json.JSONObject("""
                {"streamConnected":true,"soc":47,"socCar":47,"battVoltageV":328,"battCurrentA":1.6,
                 "rangeKm":58,"energyWh":8300,"expectedCellCount":100,"expectedCellTempCount":14,
                 "lvBatteryV":13.4,"socRaw":100,"dcdcHiA":0.9,"dcdcLoA":21,"dcdcW":280,"dcdcOn":true,
                 "isgVoltageV":327.5,"isgCurrentA":0,"cabinThermW":0,"battThermW":0,
                 "vehicle":{"cells":100,"seenCells":100,"sensors":14,"capacityAh":61,"usableWh":17520},
                 "soh":{"pct":95,"source":"CAN"},"bms":{"leftWh":8300,"roomWh":9220,"sohPct":95},
                 "signals":{"SOC_BMS":{"v":47.4},"SOC_DISPLAY":{"v":47}},
                 "hybrid":{"combinedRangeKm":801,"fuelRangeKm":743,"fuelPct":44,"engineRpm":0,"hybridHoldSoc":30},
                 "flow":{"obcState":10,"obcHandle":1,"dcHandle":0,"obcV":0,"obcA":0},
                 "cells":[{"cell":76,"millivolts":3281},{"cell":77,"millivolts":3282},{"cell":78,"millivolts":3282}],
                 "cellTemps":[{"sensor":5,"tempC":29}]}
                """);
        SchematicData view = new SchematicData(data);
        assertEquals("47.0%", view.soc);
        assertEquals(100, view.cellCount);
        assertEquals(14, view.temperatures.length);
        assertTrue(Double.isNaN(view.cells[0]));
        assertTrue(Double.isNaN(view.temperatures[0]));
        assertEquals("58", view.rangeKm);
        assertEquals("8.3 kWh", view.energyLeft);
        assertEquals(801, view.combinedRangeKm, 0);
        assertEquals("100 %", view.lvSoc);
        assertFalse(view.charging);
        assertEquals(UiFormat.MISSING, view.loadPower[0]);
        assertEquals(UiFormat.MISSING, view.loadPower[3]);
        List<DataSheet.Row> rows = DataSheet.rows(data, false);
        assertFalse(rows.stream().anyMatch(r -> "Motor".equals(r.item)));
        assertTrue(rows.stream().anyMatch(r -> "Hybrid hold target SOC".equals(r.item) && "30 %".equals(r.value)));
        assertTrue(rows.stream().anyMatch(r -> "Usable energy".equals(r.item) && "17.52 kWh".equals(r.value)));
    }
}
