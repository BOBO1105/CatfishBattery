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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Minimal non-identifying samples from the owner's bare P145 export, 2026-12-02.
 * Offline protocol regression only. Raw diagnostic data and screenshots remain outside git. */
public class Starship72025Test {
    private static final long NOW = System.currentTimeMillis();

    @Before public void start() {
        clean();
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7_2025);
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
        String ref = Source.CAN.equals(source) ? CapiHybridSignals.P145_CAN_REFERENCES.get(name) : null;
        return new PropertySelector(null, ref == null ? name : ref, source, 0, null);
    }

    private static PropertyRecord record(String source, String name, int area, String value,
                                         boolean initialized, long generation) {
        String ref = Source.CAN.equals(source) ? CapiHybridSignals.P145_CAN_REFERENCES.get(name) : null;
        PropertyDescriptor d = new PropertyDescriptor(source, 123L, "", ref == null ? Collections.emptyList()
                : Collections.singletonList(ref), "", name, "", "", "", area, "", "FLOAT", "R", "",
                Collections.emptyList(), null, generation);
        Value v = new Value(ValueType.STRING, value, null, null, null, value, value, initialized,
                initialized ? Status.AVAILABLE : Status.PENDING, NOW);
        return new PropertyRecord("", selector(source, name), source, d, v, Status.OK, "", Collections.emptyList());
    }

    private static void send(String source, String name, String value) {
        EvccApiChannel.acceptRecord(record(source, name, 0, value, true, 1), NOW);
    }

    private static double scalar(int key) {
        Double n = EvccApiChannel.scalar(key, -1e9, 1e9);
        assertNotNull("missing canonical key " + key, n);
        return n;
    }

    @Test public void bareP145IsItsOwnModelAndDoesNotBorrowThe2026Capabilities() {
        assertEquals(VehicleProfile.Model.STARSHIP_7_2025, VehicleProfile.detectModel(" P145 ", "", null));
        assertEquals(VehicleProfile.Model.STARSHIP_7, VehicleProfile.detectModel("P145-A1-E04", "DHU650G", null));
        assertEquals(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("P145-A1", "IHU039G", null));
        assertEquals(VehicleProfile.Model.EX5_EMI, VehicleProfile.detectModel("Geely EX5", "antora1000_p145", null));
        assertEquals(VehicleProfile.Model.GALAXY_L6_EMI, VehicleProfile.detectModel("FS12-A1", "", null));
        assertNull(VehiclePlatform.of("IHU039G")); // generic product does not identify a vehicle platform
        assertEquals("银河星舰 7（25 款）", VehicleProfile.displayTitle(VehicleProfile.model(), "P145", "", true));
        assertTrue(VehicleProfile.readsCapiHybridTelemetry());
        assertTrue(VehicleProfile.hasApvpHybridFuelReadings());
        assertFalse(VehicleProfile.hasAdaptApiHybridCluster());
        assertTrue(VehicleProfile.hasCombustionEngine());
        assertTrue(VehicleProfile.rangeRemainingIsCombined());
        assertFalse(VehicleProfile.lvSocNotReported());
        assertTrue(VehicleProfile.usesEnergyDistributionThermalLoads());
        assertFalse(VehicleProfile.thermalPowerNotReported());
        assertFalse(VehicleProfile.zeroFuelPairIsUnreported());
        assertFalse(VehicleProfile.becmSohReadable());
        assertTrue(VehicleProfile.hasNativeCanStream());
        assertTrue(VehicleProfile.showsPackSchematic());
        assertTrue(VehicleProfile.showsCellsView());
        assertEquals("CNY", BatterySettings.defaultCurrency);
        assertTrue(Double.isNaN(VehicleProfile.capacityAh()));
        assertEquals(0, VehicleProfile.seenCells());
        VehicleProfile.setManual(VehicleProfile.Model.STARSHIP_7);
        assertEquals(VehicleProfile.Route.UNMATCHED, VehicleProfile.route());
        assertFalse(VehicleProfile.hasNativeCanStream());
        assertFalse(VehicleProfile.becmSohReadable());
    }

    @Test public void selectorsUseOnlyVerifiedSourcesAndExcludePlaceholders() {
        List<PropertySelector> all = EvccApiChannel.buildSelectors(Collections.emptyList());
        assertTrue(all.size() <= EvccApiProtocol.MAX_PROPERTY_SUBSCRIPTIONS);
        assertEquals(all.size(), new HashSet<>(all).size());
        for (PropertySelector s : all) {
            assertNotEquals(Source.AUTO, s.source);
            assertNotEquals(Source.ADAPT_API, s.source);
            assertEquals(Integer.valueOf(0), s.areaId);
            assertNull(s.id);
            assertFalse(Arrays.asList("EV_BATTERY_LEVEL", "INFO_EV_BATTERY_CAPACITY", "INFO_FUEL_CAPACITY",
                    "DischrgPwrExceedFlt", "BattCpEstimdRaw", "TotDrvPwrAct").contains(s.name));
            if (Source.CAN.equals(s.source)) assertTrue(s.name.startsWith("can:bus"));
        }
        assertTrue(all.contains(selector(Source.APVP, "PercOfFuLvlIndcn")));
        assertTrue(all.contains(selector(Source.CAPI, "FUEL_LEVEL")));
        assertTrue(all.contains(selector(Source.CAN, "DstToEmptyIndcdDstToEmpty")));
        assertEquals("can:bus1:0x2a62e452/0", selector(Source.CAN, "DstToEmptyIndcdDstToEmpty").name);
        assertTrue(all.contains(selector(Source.APVP, "AcEgyDistbn")));
        assertTrue(all.contains(selector(Source.CAN, "AcEgyDistbn")));
        assertTrue(all.contains(selector(Source.APVP, "ThmEgyDistbn")));
        assertTrue(all.contains(selector(Source.CAN, "ThmEgyDistbn")));
        assertEquals("can:bus1:0x2558f67b/0", selector(Source.CAN, "AcEgyDistbn").name);
        assertEquals("can:bus1:0x2d5f4d6f/0", selector(Source.CAN, "ThmEgyDistbn").name);
        assertFalse(all.contains(selector(Source.APVP, "HvCabinThermPwrCns")));
        assertFalse(all.contains(selector(Source.APVP, "HvBattThermPwrCns")));
        assertTrue(EvccApiChannel.buildSelectors(Collections.singletonList(
                new SourceState(Source.ADAPT_API, Status.AVAILABLE, "", 1, NOW))).isEmpty());
        List<PropertySelector> nativeOnly = EvccApiChannel.buildSelectors(Collections.singletonList(
                new SourceState(Source.APVP, Status.AVAILABLE, "", 1, NOW)));
        assertFalse(nativeOnly.isEmpty());
        assertTrue(nativeOnly.stream().allMatch(s -> Source.APVP.equals(s.source)));
    }

    @Test public void energyAndSocUseBmsAndExplicitClusterReadings() {
        send(Source.CAPI, "EV_BATTERY_LEVEL", "150000");
        send(Source.CAPI, "INFO_EV_BATTERY_CAPACITY", "150000");
        VhalStream.floats().put(CarSignals.EV_BATTERY_LEVEL, 150000f);
        assertFalse(CarSignals.get(CarSignals.Q.ENERGY_LEFT).known());
        send(Source.CAN, "HvBattEgyAvlDcha1", "16040");
        send(Source.CAN, "HvBattEgyAvlChrg1", "1420");
        send(Source.CAN, "HvBattEgyCdn", "96.5");
        send(Source.APVP, "HvBattCap", "61.0");
        send(Source.CAN, "HvBattSocLimMin", "3");
        send(Source.CAN, "HvBattSocLimMax", "100");
        send(Source.APVP, "HvBattSoc", "91.85");
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        send(Source.ADAPT_API, "TYPE_EV_BATTERY_PERCENTAGE", "12"); // not a P145 source
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        send(Source.APVP, "DispHvBattLvlOfChrg", "92");
        assertEquals(92, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        assertEquals(91.85, CarSignals.value(CarSignals.Q.SOC_BMS), 1e-6);
        assertEquals(16040, CarSignals.value(CarSignals.Q.ENERGY_LEFT), 0);
        assertEquals(17460, CarSignals.value(CarSignals.Q.USABLE), 0);
        assertEquals(17460, VehicleProfile.usableWh());
        assertEquals(61, VehicleProfile.capacityAh(), 0);
        assertEquals(96.5, EvccApiChannel.bmsEnergyReading(NOW).sohPct, 0);
    }

    @Test public void electricFuelAndCombinedRangeHaveDifferentMeanings() {
        send(Source.CAPI, "RANGE_REMAINING", "554");
        send(Source.APVP, "DstEstimdToEmptyForDrvgElec", "109"); // different algorithm, not displayed range
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.EV_RANGE_KM, 0, 1500));
        send(Source.APVP, "DstEstimdToEmptyForDrvgElecIndcdDstToEmpty", "92");
        send(Source.APVP, "DstToEmptyIndcdDstToEmpty", "462");
        send(Source.APVP, "PercOfFuLvlIndcn", "35");
        assertEquals(92, scalar(VehicleBatteryReader.EV_RANGE_KM), 0);
        assertEquals(462, scalar(VehicleBatteryReader.FUEL_RANGE_KM), 0);
        assertEquals(554, scalar(VehicleBatteryReader.RANGE_KM), 0);
        assertEquals(35, scalar(VehicleBatteryReader.FUEL_PERCENT), 0);
        send(Source.CAN, "TotDstToEmptyDstToEmpty", "554");
        EvccApiChannel.handleSourceState(0, new SourceState(Source.CAPI, Status.UNAVAILABLE, "", 2, NOW));
        assertEquals(554, scalar(VehicleBatteryReader.RANGE_KM), 0);
    }

    @Test public void fuelVolumeIsLitresFromApvpOrCanAndMillilitresFromCapi() {
        send(Source.CAPI, "INFO_FUEL_CAPACITY", "15000"); // smaller than actual fuel volume; not a tank size
        send(Source.CAPI, "FUEL_LEVEL", "19600");
        assertEquals(19.6, scalar(CapiHybridSignals.FUEL_LITERS), 1e-6);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.FUEL_PERCENT, 0, 100));
        send(Source.CAN, "FuLvlIndcdFuLvlValFromFuTbl", "19.6");
        send(Source.APVP, "FuLvlIndcdFuLvlValFromFuTbl", "20.0"); // synthetic preference check
        assertEquals(20, scalar(CapiHybridSignals.FUEL_LITERS), 0);
        EvccApiChannel.acceptRecord(record(Source.APVP, "FuLvlIndcdFuLvlValFromFuTbl", 0, "0", false, 1), NOW);
        assertEquals(19.6, scalar(CapiHybridSignals.FUEL_LITERS), 1e-6);
        EvccApiChannel.handleSourceState(0, new SourceState(Source.CAN, Status.UNAVAILABLE, "", 2, NOW));
        send(Source.CAPI, "FUEL_LEVEL", "-1");
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.FUEL_LITERS, 0, 200));
        send(Source.CAPI, "FUEL_LEVEL", "0");
        assertEquals(0, scalar(CapiHybridSignals.FUEL_LITERS), 0); // a valid empty tank is not missing
    }

    @Test public void fuelDoesNotAcceptWrongAreasOrOldSourceGenerations() {
        EvccApiChannel.acceptRecord(record(Source.APVP, "PercOfFuLvlIndcn", 1, "99", true, 1), NOW);
        send(Source.CAPI, "PercOfFuLvlIndcn", "99");
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.FUEL_PERCENT, 0, 100));
        send(Source.APVP, "PercOfFuLvlIndcn", "35");
        assertEquals(35, scalar(VehicleBatteryReader.FUEL_PERCENT), 0);
        EvccApiChannel.handleSourceState(0, new SourceState(Source.APVP, Status.AVAILABLE, "", 2, NOW));
        send(Source.APVP, "PercOfFuLvlIndcn", "99");
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.FUEL_PERCENT, 0, 100));
    }

    @Test public void cellPayloadAndTemperatureMuxUseObservedCountsAndKeepSourcePairsTogether() {
        send(Source.APVP, "PA_HvBattCellUIInfo_Res",
                "availability=0, data=[0, 0, 0, 0, 1, 77, 103, 75, 103, -24, 1, 78, 103, 76, 103, -24, 1, 79, 103, 77, 103, -16, 0, 0, 0, 0, 0, 0], format=0, status=0");
        assertEquals(100, VehicleProfile.seenCells());
        assertEquals(3, EvccApiChannel.cells().size());
        assertEquals(75, EvccApiChannel.cells().get(0).cell);
        assertEquals(3325, EvccApiChannel.cells().get(0).millivolts);
        send(Source.APVP, "HvBattCellTNr", "14");
        send(Source.APVP, "HvBattCellTInfoHvBattTSnsrNr", "3");
        send(Source.CAN, "HvBattCellTInfoHvBattSnsrT", "17"); // not the APVP pair
        assertTrue(EvccApiChannel.cellTemps().isEmpty());
        send(Source.APVP, "HvBattCellTInfoHvBattSnsrT", "18");
        assertEquals(14, VehicleProfile.sensorCount());
        assertEquals(1, EvccApiChannel.cellTemps().size());
        send(Source.APVP, "CellUMax", "3.3270001");
        assertEquals(3.327, scalar(ApvpBatteryStream.CELL_U_MAX), 1e-6);
    }

    @Test public void nativeApvpResolvesFuelByNameWithoutGuessingIds() {
        Map<String, Integer> table = Map.of("TotDstToEmptyDstToEmpty", 401,
                "DstToEmptyIndcdDstToEmpty", 402, "PercOfFuLvlIndcn", 403,
                "FuLvlIndcdFuLvlValFromFuTbl", 404, "DispHvBattLvlOfChrg", 405,
                "DstEstimdToEmptyForDrvgElecIndcdDstToEmpty", 406,
                "DstEstimdToEmptyForDrvgElec", 407); // synthetic IDs; the wrong electric name must not be used
        ApvpBatteryStream.Plan plan = ApvpBatteryStream.plan(table, false, true);
        assertEquals(6, plan.resolved);
        for (int i = 0; i < plan.ids.length; i++) if (plan.names[i] != null) {
            assertEquals(table.get(plan.names[i]).intValue(), plan.ids[i]);
            assertNotEquals("DstEstimdToEmptyForDrvgElec", plan.names[i]);
        }
        assertEquals(0, ApvpBatteryStream.plan(null, false, true).resolved);
        PackEnergy.setLatest(new PackEnergy.Reading(99999, 99999, 50, NOW));
        assertNull(PackEnergy.nativeLatest());
        assertNull(PackEnergy.decode(new CanSpiDecoder.Snapshot(NOW, Collections.emptyList()), NOW));
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_L6_EMI);
        assertEquals(2, ApvpBatteryStream.plan(table, false, true).resolved);
        send(Source.APVP, "FuLvlIndcdFuLvlValFromFuTbl", "19.6");
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.FUEL_LITERS, 0, 200));
        assertFalse(CapiHybridSignals.CAN_REFERENCES.containsKey("PercOfFuLvlIndcn"));
        assertTrue(CapiHybridSignals.CAN_REFERENCES.containsKey("DischrgPwrExceedFlt"));
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7);
        assertTrue(VehicleProfile.zeroFuelPairIsUnreported());
    }

    @Test public void holdTargetInvalidEtaAndMissingTractionDoNotBecomeChargingOrZeroLoad() {
        send(Source.APVP, "PrpsnHvBattUsgOfChrgTarSOC", "30");
        assertEquals(30, scalar(CapiHybridSignals.HOLD_SOC), 0);
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.CHARGE_TARGET, 0, 100));
        send(Source.APVP, "HvBattChrgnTiEstimd", "2047");
        send(Source.CAN, "HvBattChrgnTiEstimd", "2047");
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.CHARGE_ETA, 0, 3000));
        send(Source.APVP, "OnBdChrgrSt", "10 (Shutdown)");
        send(Source.CAN, "EngNSafeEngN", "0");
        assertEquals(10, scalar(306185799), 0);
        assertEquals(0, scalar(ApvpBatteryStream.DX11_ENGINE_RPM), 0);
        EvccApiChannel.acceptRecord(record(Source.CAN, "WhlMotSysIdc", 0, "0", false, 1), NOW);
        assertNull(EvccApiChannel.scalar(ApvpBatteryStream.WHL_MOT_A, -1000, 1000));
        assertTrue(Double.isNaN(SchematicReadings.motorPower(0, Double.NaN)));
        send(Source.APVP, "BattSocRaw", "100");
        assertEquals(100, scalar(VehicleBatteryReader.SOC_RAW), 0);
        send(Source.APVP, "BattCpEstimdRaw", "32");
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_CAP_ESTIMD, 0, 100));
        send(Source.APVP, "DischrgPwrExceedFlt", "0");
        assertNull(EvccApiChannel.scalar(306185808, 0, 255));
    }

    @Test public void diagnosticsReportActualFuelSourcesAndConvertedUnits() {
        send(Source.CAPI, "FUEL_LEVEL", "19600");
        send(Source.APVP, "PercOfFuLvlIndcn", "35");
        EvccApiChannel.PropertyRow row = EvccApiChannel.statusSnapshot().properties.stream()
                .filter(r -> "Fuel volume".equals(r.label)).findFirst().orElse(null);
        assertNotNull(row);
        assertEquals(EvccApiChannel.Route.EVCC, row.route);
        assertEquals("19.6 L", row.valueText);
        assertTrue(row.sourceDetail.contains("CAPI"));
    }

    @Test public void energyDistributionThermalLoadsPreferApvpFallBackToCanAndRejectSentinel() throws Exception {
        send(Source.APVP, "AcEgyDistbn", "400");
        send(Source.CAN, "AcEgyDistbn", "380");
        send(Source.APVP, "ThmEgyDistbn", "0");
        assertEquals(400, scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W), 0);
        assertEquals(0, scalar(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W), 0);
        EvccApiChannel.PropertyRow cabinRow = EvccApiChannel.statusSnapshot().properties.stream()
                .filter(r -> "Cabin climate".equals(r.label)).findFirst().orElse(null);
        assertNotNull(cabinRow);
        assertEquals("400 W", cabinRow.valueText);
        assertTrue(cabinRow.sourceDetail.contains("AcEgyDistbn"));
        // Pending APVP falls back cleanly to CAN; raw 1023 (20460 W) is rejected.
        EvccApiChannel.acceptRecord(record(Source.APVP, "AcEgyDistbn", 0, "0", false, 1), NOW);
        assertEquals(380, scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W), 0);
        send(Source.CAN, "AcEgyDistbn", "20460");
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 0, 20440));
        send(Source.APVP, "ThmEgyDistbn", "20460");
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W, 0, 20440));
        // Native APVP resolves AcEgyDistbn / ThmEgyDistbn by name and skips dead HvCabinThermPwrCns.
        ApvpBatteryStream.Plan plan = ApvpBatteryStream.plan(Map.of(
                "AcEgyDistbn", 306184751, "ThmEgyDistbn", 306184752,
                "HvCabinThermPwrCns", 306184675, "HvBattThermPwrCns", 306184674), false, true);
        assertEquals(2, plan.resolved);
        List<DataSheet.Row> rows = DataSheet.rows(new JSONObject().put("cabinThermW", 400).put("battThermW", 0), false);
        assertTrue(rows.stream().anyMatch(r -> "Cabin climate".equals(r.item) && "400 W".equals(r.value) && "AcEgyDistbn".equals(r.source)));
        assertTrue(rows.stream().anyMatch(r -> "Battery thermal".equals(r.item) && "0 W".equals(r.value) && "ThmEgyDistbn".equals(r.source)));
    }

    @Test public void snapshotProjectionShowsElectricRangeAndHonestPowerAndEnergy() throws Exception {
        JSONObject data = new JSONObject("""
                {"streamConnected":true,"soc":92,"socCar":92,"battVoltageV":332.25,"battCurrentA":0.5,
                 "rangeKm":92,"energyWh":16040,"expectedCellCount":100,"expectedCellTempCount":14,
                 "lvBatteryV":13.8,"socRaw":100,"dcdcHiA":0.4,"dcdcLoA":10.5,"dcdcW":120,"dcdcOn":true,
                 "isgVoltageV":332.5,"isgCurrentA":0,"cabinThermW":0,"battThermW":0,
                 "vehicle":{"cells":100,"seenCells":100,"sensors":14,"capacityAh":61,"usableWh":17460},
                 "soh":{"pct":96.5,"source":"CAN"},"bms":{"leftWh":16040,"roomWh":1420,"sohPct":96.5},
                 "signals":{"SOC_BMS":{"v":91.85},"SOC_DISPLAY":{"v":92}},
                 "hybrid":{"combinedRangeKm":554,"fuelRangeKm":462,"fuelPct":35,"fuelLiters":19.6,"engineRpm":0,"hybridHoldSoc":30},
                 "flow":{"obcState":10,"obcHandle":0,"dcHandle":0,"obcV":0,"obcA":0,"rangeMode":2},
                 "cells":[{"cell":75,"millivolts":3325},{"cell":76,"millivolts":3325},{"cell":77,"millivolts":3326}],
                 "cellTemps":[{"sensor":3,"tempC":18}]}
                """);
        SchematicData view = new SchematicData(data);
        assertEquals("92.0%", view.soc);
        assertEquals(100, view.cellCount);
        assertEquals(14, view.temperatures.length);
        assertTrue(Double.isNaN(view.cells[0]));
        assertTrue(Double.isNaN(view.temperatures[0]));
        assertEquals("92", view.rangeKm);
        assertEquals("16.0 kWh", view.energyLeft);
        assertEquals(554, view.combinedRangeKm, 0);
        assertEquals(462, view.fuelRangeKm, 0);
        assertEquals("100 %", view.lvSoc);
        assertEquals("", view.dcEfficiency);
        assertFalse(view.charging);
        assertEquals(UiFormat.MISSING, view.loadPower[0]);
        assertEquals(UiFormat.MISSING, view.loadPower[3]);
        List<DataSheet.Row> rows = DataSheet.rows(data, false);
        assertFalse(rows.stream().anyMatch(r -> "Converter efficiency".equals(r.item)));
        assertTrue(rows.stream().anyMatch(r -> "Fuel volume".equals(r.item) && "19.6 L".equals(r.value)));
        assertTrue(rows.stream().anyMatch(r -> "Usable energy".equals(r.item) && "17.46 kWh".equals(r.value)));
    }
}
