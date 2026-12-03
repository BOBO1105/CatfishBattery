package com.catfish.battery;

import static org.junit.Assert.*;

import com.catfish.battery.EvccApiProtocol.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * End-to-end JVM verification of Lynk & Co Z20 (se1000_e335_slave, pure EV) telemetry adaptation,
 * anchored to real-car stationary VHAL + APVP observations (2026-12-03).
 */
public class LynkZ20Test {
    @Before @After public void clean() {
        EvccApiChannel.resetForTest();
        VehicleProfile.reset();
        I18n.setZh(false);
    }

    private static void useZ20() {
        VehicleProfile.applyIdentity(VehicleProfile.identify("se1000_e335_slave", "se1000_e335_slave_car", "SiEngine"));
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
    }

    private static PropertyRecord vhalRec(int id, int area, String name, String dataType, double val, boolean isLong) {
        PropertySelector sel = new PropertySelector((long) id, "", Source.VHAL, area, null);
        PropertyDescriptor d = new PropertyDescriptor(Source.VHAL, id, "", Collections.emptyList(), "", name,
                null, "", "", area, "", dataType, "R", "", Collections.emptyList(), null, 1);
        Value v = isLong
                ? new Value(ValueType.LONG, null, (long) val, null, null, null, "", true, Status.AVAILABLE, 1000)
                : new Value(ValueType.DOUBLE, null, null, val, null, null, "", true, Status.AVAILABLE, 1000);
        return new PropertyRecord("", sel, Source.VHAL, d, v, Status.OK, "", Collections.emptyList());
    }

    private static PropertyRecord apvpRec(String name, String dataType, double val, boolean isLong) {
        PropertySelector sel = new PropertySelector(null, name, Source.APVP, 0, null);
        PropertyDescriptor d = new PropertyDescriptor(Source.APVP, 0, "", Collections.emptyList(), "", name,
                null, "", "", 0, "", dataType, "R", "", Collections.emptyList(), null, 1);
        Value v = isLong
                ? new Value(ValueType.LONG, null, (long) val, null, null, null, "", true, Status.AVAILABLE, 1000)
                : new Value(ValueType.DOUBLE, null, null, val, null, null, "", true, Status.AVAILABLE, 1000);
        return new PropertyRecord("", sel, Source.APVP, d, v, Status.OK, "", Collections.emptyList());
    }

    @Test public void nativeApvpLoadsE335TableAndResolvesZ20PureEvSignalsOnly() throws Exception {
        File dir = Files.createTempDirectory("z20-apvp-test").toFile();
        try {
            String json = "["
                    + "{\"id\":{\"name\":\"HvBattUDc\",\"value\":308282769}},"
                    + "{\"id\":{\"name\":\"HvBattIDc1\",\"value\":308282764}},"
                    + "{\"id\":{\"name\":\"HvBattCap\",\"value\":308282761}},"
                    + "{\"id\":{\"name\":\"BookChrgnTarValFb\",\"value\":308282724}},"
                    + "{\"id\":{\"name\":\"DstEstimdToEmptyForDrvgElec\",\"value\":306185592}},"
                    + "{\"id\":{\"name\":\"DstEstimdToEmptyForTarSoc1\",\"value\":306185594}},"
                    + "{\"id\":{\"name\":\"ShowTypOfDTESet\",\"value\":289407267}},"
                    + "{\"id\":{\"name\":\"WhlMotSysUdc\",\"value\":308282813}},"
                    + "{\"id\":{\"name\":\"WhlMotSysIdc\",\"value\":308282812}},"
                    + "{\"id\":{\"name\":\"IsgUDc\",\"value\":308282774}},"
                    + "{\"id\":{\"name\":\"IsgIDc\",\"value\":308282773}},"
                    + "{\"id\":{\"name\":\"EngNSafeEngN\",\"value\":308282823}},"
                    + "{\"id\":{\"name\":\"LeFrntTireMsgT\",\"value\":306186201}},"
                    + "{\"id\":{\"name\":\"RiFrntTireMsgT\",\"value\":306186282}},"
                    + "{\"id\":{\"name\":\"LeReTireMsgT\",\"value\":306186210}},"
                    + "{\"id\":{\"name\":\"RiReTireMsgT\",\"value\":306186291}}"
                    + "]";
            Files.write(new File(dir, "e335_cn_apvp_signal_config.json").toPath(), json.getBytes(StandardCharsets.UTF_8));

            useZ20();
            Map<String, Integer> table = ApvpSignalConfig.loadPlatformTable(dir, VehicleProfile.dx11ApvpTableName());
            assertNotNull(table);
            assertEquals(Integer.valueOf(308282724), table.get("BookChrgnTarValFb"));
            assertNull(ApvpSignalConfig.loadDx11(dir)); // DX11 file absent on Z20

            ApvpBatteryStream.Plan plan = ApvpBatteryStream.plan(table, true);
            assertTrue(plan.resolved >= 12);
            List<String> subscribed = java.util.Arrays.asList(plan.names);
            assertTrue(subscribed.contains("BookChrgnTarValFb"));
            assertTrue(subscribed.contains("DstEstimdToEmptyForDrvgElec"));
            assertTrue(subscribed.contains("DstEstimdToEmptyForTarSoc1"));
            assertTrue(subscribed.contains("LeFrntTireMsgT"));
            assertTrue(subscribed.contains("WhlMotSysUdc"));
            // PHEV-only signals stay unsubscribed on Z20
            assertFalse(subscribed.contains("EngNSafeEngN"));
            assertFalse(subscribed.contains("IsgUDc"));
            assertFalse(subscribed.contains("IsgIDc"));
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }

    @Test public void evccSelectorsIsolateZ20PureEvFromDx11HybridSignals() {
        useZ20();
        List<PropertySelector> z20Sel = EvccApiChannel.buildSelectors(Collections.emptyList());
        assertTrue(z20Sel.contains(new PropertySelector((long) Lynk08Vhal.Z20_CLUSTER_PERCENT, "", Source.VHAL, 0, null)));
        assertTrue(z20Sel.contains(new PropertySelector((long) Lynk08Vhal.CHARGING_RANGE_ID, "", Source.VHAL, 0, null)));
        assertTrue(z20Sel.contains(new PropertySelector(null, "BookChrgnTarValFb", Source.APVP, 0, null)));
        assertTrue(z20Sel.contains(new PropertySelector(null, "DstEstimdToEmptyForTarSoc1", Source.APVP, 0, null)));
        assertTrue(z20Sel.contains(new PropertySelector(null, "LeFrntTireMsgT", Source.APVP, 0, null)));
        // Hybrid / offset-buggy VHAL signals excluded on Z20
        assertFalse(z20Sel.contains(new PropertySelector((long) Lynk08Vhal.FUEL_PERCENT_ID, "", Source.VHAL, 0, null)));
        assertFalse(z20Sel.contains(new PropertySelector((long) Lynk08Vhal.COMBINED_RANGE_ID, "", Source.VHAL, 0, null)));
        assertFalse(z20Sel.contains(new PropertySelector((long) Lynk08Vhal.TIRE_TEMP_ID, "", Source.VHAL, 1, null)));
        assertFalse(z20Sel.contains(new PropertySelector(null, "EngNSafeEngN", Source.APVP, 0, null)));
        assertFalse(z20Sel.contains(new PropertySelector(null, "IsgIDc", Source.APVP, 0, null)));

        // 2023 Lynk 08 keeps its exact PHEV set without Z20-only additions
        VehicleProfile.reset();
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        List<PropertySelector> dx11Sel = EvccApiChannel.buildSelectors(Collections.emptyList());
        assertTrue(dx11Sel.contains(new PropertySelector((long) Lynk08Vhal.FUEL_PERCENT_ID, "", Source.VHAL, 0, null)));
        assertTrue(dx11Sel.contains(new PropertySelector((long) Lynk08Vhal.TIRE_TEMP_ID, "", Source.VHAL, 1, null)));
        assertFalse(dx11Sel.contains(new PropertySelector((long) Lynk08Vhal.Z20_CLUSTER_PERCENT, "", Source.VHAL, 0, null)));
        assertFalse(dx11Sel.contains(new PropertySelector(null, "BookChrgnTarValFb", Source.APVP, 0, null)));
        assertFalse(dx11Sel.contains(new PropertySelector(null, "LeFrntTireMsgT", Source.APVP, 0, null)));
    }

    @Test public void z20CarSignalsAndPropertyRowsUseCltcRatedRangeTargetSocAndApvpTireTemps() {
        useZ20();
        long now = 10_000L;
        EvccApiChannel.acceptRecord(vhalRec(Lynk08Vhal.Z20_CLUSTER_PERCENT, 0, "DispHvBattLvlOfChrg", "Float", 74.0, false), now);
        EvccApiChannel.acceptRecord(vhalRec(Lynk08Vhal.ELECTRIC_RANGE, 0, "SENSOR_TYPE_ENDURANCE_MILEAGE_EV", "Float", 302.0, false), now);
        EvccApiChannel.acceptRecord(vhalRec(Lynk08Vhal.CHARGING_RANGE_ID, 0, "TYPE_CHARGING_ENDURANCE_MILEAGE", "Float", 422.0, false), now);
        EvccApiChannel.acceptRecord(apvpRec("ShowTypOfDTESet", "Int32", 2, true), now);
        EvccApiChannel.acceptRecord(apvpRec("DstEstimdToEmptyForDrvgElec", "Int32", 394, true), now);
        EvccApiChannel.acceptRecord(apvpRec("DstEstimdToEmptyForTarSoc1", "Int32", 422, true), now);
        EvccApiChannel.acceptRecord(apvpRec("BookChrgnTarValFb", "Float", 100.0, false), now);
        EvccApiChannel.acceptRecord(apvpRec("WhlMotSysIdc", "Float", 0.0, false), now);
        EvccApiChannel.acceptRecord(apvpRec("LeFrntTireMsgT", "Int32", 19, true), now);

        assertEquals(74.0, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0.001);
        assertEquals(2.0, CarSignals.value(CarSignals.Q.RANGE_MODE), 0.001);
        // Rated remaining range (CLTC 394 km) works even when ShowTypOfDTESet == 2 (dynamic)
        assertEquals(394.0, CarSignals.value(CarSignals.Q.RANGE_RATED), 0.001);
        assertEquals(422.0, CarSignals.value(CarSignals.Q.FULL_RANGE), 0.001);

        List<EvccApiChannel.PropertyRow> rows = EvccApiChannel.statusSnapshot().properties;
        boolean sawChargeTarget = false, sawMotor = false, sawTireT = false;
        for (EvccApiChannel.PropertyRow r : rows) {
            assertFalse("Pure-EV Z20 must not show Hybrid group: " + r.label, "Hybrid".equals(r.group));
            assertNotEquals("Fuel level", r.label);
            assertNotEquals("Combined range", r.label);
            if ("Charge target".equals(r.label)) { sawChargeTarget = true; assertEquals("100 %", r.valueText); }
            if ("Motor current".equals(r.label)) { sawMotor = true; assertTrue(r.sourceDetail.contains("WhlMotSysIdc")); }
            if ("Tire temperature".equals(r.label)) { sawTireT = true; assertEquals("19 °C", r.valueText); }
        }
        assertTrue(sawChargeTarget);
        assertTrue(sawMotor);
        assertTrue(sawTireT);
    }

    @Test public void z20SchematicStatusFactsAndDataSheetArePureEvWithDerivedDcdcFallback() throws Exception {
        useZ20();
        JSONObject data = new JSONObject()
                .put("streamConnected", true)
                .put("soc", 74.0)
                .put("socCar", 74.0)
                .put("rangeKm", 302.0)
                .put("battVoltageV", 440.0)
                .put("battCurrentA", 0.4)
                .put("dcdcOn", true)
                .put("dcdcHiA", 0.3)
                .put("dcdcLoA", 11.7)
                .put("dcdcW", 0.0) // dead-zero HvConvPwrAct on real Z20
                .put("lvBatteryV", 13.6)
                .put("cabinThermW", 0.0)
                .put("battThermW", 0.0)
                .put("vehicle", new JSONObject().put("model", "LYNK_Z20").put("modelName", "Lynk & Co Z20")
                        .put("ah", 150.1).put("reportedKwh", 66.044))
                .put("signals", new JSONObject()
                        .put("SOC_DISPLAY", new JSONObject().put("v", 74.0).put("src", "EVCC · VHAL TYPE_EV_BATTERY_PERCENTAGE"))
                        .put("RANGE_MODE", new JSONObject().put("v", 2.0).put("src", "EVCC · APVP ShowTypOfDTESet"))
                        .put("RANGE_RATED", new JSONObject().put("v", 394.0).put("src", "EVCC · APVP DstEstimdToEmptyForDrvgElec"))
                        .put("FULL_RANGE", new JSONObject().put("v", 422.0).put("src", "EVCC · APVP DstEstimdToEmptyForTarSoc1")))
                .put("flow", new JSONObject()
                        .put("rangeMode", 2).put("ratedRemainKm", 394.0).put("fullRangeKm", 422.0)
                        .put("targetSoc", 100.0).put("whlMotV", 440.25).put("whlMotA", 0.0).put("whlMotW", 0.0))
                .put("hybrid", new JSONObject()
                        .put("driveMode", 16).put("regenLevel", 2)
                        .put("tripAvgElc", 13.8).put("tripDistanceKm", 7163.7)
                        .put("energyDrivingPct", 80).put("energyClimatePct", 5)
                        .put("energyBatteryPct", 0).put("energyOtherPct", 15)
                        .put("cabinTempC", 21.8).put("ambientTempC", 20.0)
                        .put("tirePressureFl", 2.7).put("tirePressureFr", 2.7)
                        .put("tirePressureRl", 2.8).put("tirePressureRr", 2.8)
                        .put("tireTempFl", 19).put("tireTempFr", 19).put("tireTempRl", 23).put("tireTempRr", 19)
                        .put("maintenanceKm", 12426).put("maintenanceDays", 258)
                        .put("thermalRunaway", 0).put("batteryWarning", 1));

        // 1. SchematicData: dead-zero dcdcW falls back to 13.6 * 11.7 = 159.12 W; both Rated & Dynamic ranges shown
        SchematicData s = new SchematicData(data);
        assertEquals(13.6 * 11.7, s.dcdcPowerW, 0.1);
        assertEquals("Standard", s.driveModeBadge);
        assertEquals("394", s.rangeValues[SchematicData.RANGE_RATED_VIEW]);
        assertEquals("302", s.rangeValues[SchematicData.RANGE_DYNAMIC_VIEW]);
        assertEquals("422 km", s.rangeFull[SchematicData.RANGE_DYNAMIC_VIEW]);
        assertTrue(s.rangeShown[SchematicData.RANGE_RATED_VIEW]);
        assertTrue(s.rangeShown[SchematicData.RANGE_DYNAMIC_VIEW]);

        // 2. StatusFacts: pure-EV 6 cards with zero Hybrid / Fuel / Combined-range labels
        StatusFacts f = StatusFacts.from(data);
        assertTrue(f.hybridSummary);
        assertTrue(f.hyLegendLeft.startsWith("Drive & chassis"));
        assertFalse(f.hyLegendLeft.contains("Hybrid"));
        assertEquals("Rated-condition range", f.hyTitle[0]);
        assertEquals("394 km", f.hyVal[0]);
        assertEquals("Target 100 % · 422 km", f.hyNote[0]);
        assertEquals("Drive mode", f.hyTitle[1]);
        assertEquals("Standard", f.hyVal[1]);
        assertEquals("Regen Medium", f.hyNote[1]);
        assertEquals("13.8", f.hyVal[2]);
        assertEquals("kWh/100km · 7164 km", f.hyNote[2]);
        assertEquals("22° / 20°", f.hyVal[3]);
        assertEquals("2.7 / 2.7", f.hyVal[4]);
        assertEquals("12426 km", f.hyVal[5]);

        // 3. DataSheet: pure-EV group & motor names, dead-zero ZCU converter power omitted, APVP tire temps shown
        List<DataSheet.Row> rows = DataSheet.rows(data, false);
        boolean sawDriveGroup = false, sawTractionMotor = false, sawTireTemps = false, sawTargetSoc = false;
        for (DataSheet.Row r : rows) {
            assertNotEquals("Hybrid & powertrain", r.group);
            assertNotEquals("P1 ISG motor", r.item);
            assertNotEquals("P3 traction motor", r.item);
            assertNotEquals("Fuel level", r.item);
            assertNotEquals("Converter power (ZCU)", r.item); // dead-zero while DC-DC delivers 159 W
            if ("Drive & powertrain".equals(r.group)) sawDriveGroup = true;
            if ("Traction motor".equals(r.item)) { sawTractionMotor = true; assertTrue(r.value.contains("440.3 V")); }
            if ("Tire temperature (FL/FR/RL/RR)".equals(r.item)) { sawTireTemps = true; assertEquals("19 / 19 / 23 / 19 °C", r.value); }
            if ("Charge target".equals(r.item)) { sawTargetSoc = true; assertEquals("100 %", r.value); }
        }
        assertTrue(sawDriveGroup);
        assertTrue(sawTractionMotor);
        assertTrue(sawTireTemps);
        assertTrue(sawTargetSoc);
    }

    @Test public void syntheticSignalKeysHaveZeroCollisionsAcrossAllVehicles() {
        int[] keys = {
                // ApvpBatteryStream & VehicleBatteryReader (0x7F00xxxx)
                ApvpBatteryStream.SENSOR_COUNT, ApvpBatteryStream.RANGE_MODE, ApvpBatteryStream.FULL_RANGE,
                ApvpBatteryStream.RATED_REMAIN, ApvpBatteryStream.SPEED_MS,
                ApvpBatteryStream.DX11_DISPLAY_SOC, ApvpBatteryStream.DX11_ELECTRIC_RANGE,
                ApvpBatteryStream.WHL_MOT_A, ApvpBatteryStream.WHL_MOT_V,
                ApvpBatteryStream.DX11_AC_CHARGE_W, ApvpBatteryStream.DX11_V2L_POWER_W, ApvpBatteryStream.DX11_V2L_ENERGY_KWH,
                ApvpBatteryStream.DX11_ENGINE_RPM, ApvpBatteryStream.DX11_PROPULSION_MODE, ApvpBatteryStream.DX11_BATT_USAGE_MODE,
                ApvpBatteryStream.DX11_THERM_PRECOND, ApvpBatteryStream.DX11_POWER_LIMIT, ApvpBatteryStream.DX11_TOTAL_CHRG_MIN,
                VehicleBatteryReader.CABIN_EGY_DISTBN_W, VehicleBatteryReader.BATT_THM_EGY_DISTBN_W,
                ApvpBatteryStream.DX11_CHARGE_TARGET_FB,
                ApvpBatteryStream.DX11_TIRE_T_FL, ApvpBatteryStream.DX11_TIRE_T_FR,
                ApvpBatteryStream.DX11_TIRE_T_RL, ApvpBatteryStream.DX11_TIRE_T_RR,
                // EvccApiChannel CAN keys (0x7F01xxxx)
                EvccApiChannel.CAN_ENERGY_LEFT, EvccApiChannel.CAN_ROOM_WH, EvccApiChannel.CAN_SOH_PCT,
                EvccApiChannel.CAN_SOC_MIN, EvccApiChannel.CAN_SOC_MAX,
                EvccApiChannel.CAN_ODOMETER, EvccApiChannel.CAN_ODOMETER_HIRES,
                // Lynk08Vhal keys (0x7F02xxxx)
                Lynk08Vhal.KEY_COMBINED_RANGE,
                Lynk08Vhal.KEY_TIRE_P_FL, Lynk08Vhal.KEY_TIRE_P_FR, Lynk08Vhal.KEY_TIRE_P_RL, Lynk08Vhal.KEY_TIRE_P_RR,
                Lynk08Vhal.KEY_TIRE_T_FL, Lynk08Vhal.KEY_TIRE_T_FR, Lynk08Vhal.KEY_TIRE_T_RL, Lynk08Vhal.KEY_TIRE_T_RR,
                // E22hCapiSignals keys (0x7F03xxxx)
                E22hCapiSignals.AC_CHARGE_KW, E22hCapiSignals.VEH_CHARGE_STS, E22hCapiSignals.PACK_WORK_STS,
                E22hCapiSignals.OBC_CC_LINE, E22hCapiSignals.OBC_CP_LINE, E22hCapiSignals.DC_CC2_LINE,
                E22hCapiSignals.V2L_CC_LINE, E22hCapiSignals.ENERGY_DISP_RAW, E22hCapiSignals.TRIP_AVG_ELC,
                E22hCapiSignals.DRIVE_POWER_W, E22hCapiSignals.OTHER_POWER_W,
                // CapiHybridSignals keys (0x7F04xxxx)
                CapiHybridSignals.HOLD_SOC, CapiHybridSignals.FUEL_LITERS,
                CapiHybridSignals.CLIMATE_POWER_W, CapiHybridSignals.BATTERY_CLIMATE_POWER_W,
                // E245CanSignals keys (0x7F05xxxx)
                E245CanSignals.ODOMETER_BACKUP
        };
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (int k : keys) {
            assertTrue("Duplicate synthetic key: 0x" + Integer.toHexString(k), seen.add(k));
        }
    }
}
