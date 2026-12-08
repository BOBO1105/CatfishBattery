package com.catfish.battery;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class VehicleProfileTest {
    @Test public void unmatchedTitleShowsReportedCodeWithoutSelectingAnotherProtocol() {
        for (String code : new String[]{"P145", "EX5", "DX11", "E371-A2", "DX11-A2"}) {
            assertEquals(code, VehicleProfile.displayTitle(VehicleProfile.Model.GENERIC, " " + code + " ", "DHU", true));
            assertEquals(code, VehicleProfile.displayTitle(VehicleProfile.Model.GENERIC, code, "DHU", false));
        }
        assertEquals("DHU067L", VehicleProfile.displayTitle(VehicleProfile.Model.GENERIC, "unknown", "DHU067L", true));
        assertEquals(UiFormat.MISSING, VehicleProfile.displayTitle(VehicleProfile.Model.GENERIC, null, "", true));
        assertEquals("银河 E5", VehicleProfile.displayTitle(VehicleProfile.Model.GALAXY_E5, "E245", "DHU647G", true));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("P145-A2", "fs12", null));
    }

    @Before @After public void clean() { VehicleProfile.reset(); I18n.setZh(false); }

    @Test public void z20IsAPureEvOnTheDx11SignalPaths() {
        // Owner diagnostic 2026-11-25: MODEL se1000_e335_slave, PRODUCT se1000_e335_slave_car, Android 11, BEV.
        VehicleProfile.Identification id = VehicleProfile.identify("se1000_e335_slave", "se1000_e335_slave_car", "SiEngine");
        assertSame(VehicleProfile.Model.LYNK_Z20, id.model);
        assertEquals("Build.MODEL", id.source);
        assertSame(VehicleProfile.Model.LYNK_Z20, VehicleProfile.detectModel("", "se1000_e335_slave_car", null));
        assertSame(VehicleProfile.Model.LYNK_Z20, VehicleProfile.detectModel("e335", "", null));

        VehicleProfile.applyIdentity(id);
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.route()); // shared SiEngine VHAL ids
        assertTrue(VehicleProfile.usesLynk08Signals());
        assertEquals("e335_cn_apvp_signal_config.json", VehicleProfile.dx11ApvpTableName());
        assertTrue(VehicleProfile.usesDirectRatedRangeSignal());
        assertTrue(VehicleProfile.usesApvpTireTemps());
        assertTrue(VehicleProfile.usesWhlMotSingleMotor());
        assertTrue(VehicleProfile.usesApvpChargeTargetFeedback());
        // Pure EV: no engine, no combined fuel+electric range, but real pack capacity and native car-property reads.
        assertFalse(VehicleProfile.hasCombustionEngine());
        assertFalse(VehicleProfile.rangeRemainingIsCombined());
        assertTrue(VehicleProfile.reportsPackCapacity());
        assertTrue(VehicleProfile.hasNativeCarPropertyReadings());
        // No BMS detail on this car: no cell voltages, pack temps, SOH (0 hits in the owner's VHAL/APVP tables).
        assertTrue(VehicleProfile.bmsDetailNotReported());
        assertFalse(VehicleProfile.showsCellsView());
        assertFalse(VehicleProfile.showsHealthPage());
        assertTrue(VehicleProfile.hidesUnavailableReadings());
        assertTrue(VehicleProfile.lvSocNotReported());
        assertFalse(VehicleProfile.becmSohReadable());
        // Bidirectional route isolation: Z20 never falls into E245 or PHEV DX11 when another model is chosen manually.
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.routeFor(VehicleProfile.Model.LYNK_Z20, VehicleProfile.Model.EX5));
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.routeFor(VehicleProfile.Model.LYNK_Z20, VehicleProfile.Model.LYNK_08));
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.routeFor(VehicleProfile.Model.LYNK_08, VehicleProfile.Model.LYNK_Z20));
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.routeFor(VehicleProfile.Model.LYNK_08_2026, VehicleProfile.Model.LYNK_Z20));
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.routeFor(VehicleProfile.Model.LYNK_Z20, VehicleProfile.Model.LYNK_Z20));
        // title() reads the real Build.MODEL on this JVM (not the Z20), so assert the enum's fixed Chinese label.
        assertEquals("领克 Z20", VehicleProfile.Model.LYNK_Z20.zh);
    }

    @Test public void z20IsNotConfusedWithOtherLynkModels() {
        assertSame(VehicleProfile.Model.LYNK_08, VehicleProfile.detectModel("se1000_dx11_slave", "", "SiEngine"));
        assertSame(VehicleProfile.Model.LYNK_08_2026, VehicleProfile.detectModel("DX11-A1", "DHU065L", "999722"));
        assertSame(VehicleProfile.Model.LYNK_Z20, VehicleProfile.detectModel("se1000_e335_slave", "", "SiEngine"));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("se1000_e336_slave", "unknown", null));
    }

    @Test public void galaxyE5IsTheE245ModelNotTheOverseasEx5() {
        assertSame(VehicleProfile.Model.GALAXY_E5, VehicleProfile.detectModel("E245", "antora1000_e245", null));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("", "", "999722"));
        assertSame(VehicleProfile.Model.GALAXY_E5, VehicleProfile.detectModel("", "antora1000_e245", "999722"));
        assertSame(VehicleProfile.Model.EX5, VehicleProfile.detectModel("Geely EX5", "antora1000_e245", null));
        // other cars on the e245 platform are not the Galaxy E5
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E245-A1", "antora1000_e245", null));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E06_E245-A2-LITE", "antora1000_e245", null));
        assertSame(VehicleProfile.Model.EX5_EMI, VehicleProfile.detectModel("x", "antora1000_p145_eu", null));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("sdk_gcar", "sdk_gcar_x86", null));
    }

    @Test public void sharedVhalIdentifiersNeverOverrideTheConfirmedVehicleBuild() {
        VehicleProfile.Identification car = VehicleProfile.identify("se1000_dx11_slave", "", "SiEngine");
        assertSame(VehicleProfile.Model.LYNK_08, car.model);
        assertEquals("Build.MODEL", car.source);
        assertEquals("Build.PRODUCT", VehicleProfile.identify("", "se1000_dx11_slave_car", "SiEngine").source);
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("", "", "SiEngine"));
        // the 2026 Lynk 08 (DX11-A1) is its own model on the E245 data paths, never the 2023 DX11 nor the Galaxy E5
        assertSame(VehicleProfile.Model.LYNK_08_2026, VehicleProfile.detectModel("DX11-A1", "DHU065L", "999722"));
        assertSame(VehicleProfile.Model.LYNK_08_2026, VehicleProfile.detectModel("DX11-A1", "pikes_p177", "领克 08"));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("DX11-A2", "DHU065L", "999722"));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E245-A1", "antora1000_e245", "999722"));
        assertSame(VehicleProfile.Model.EX5, VehicleProfile.detectModel("Geely EX5", "antora1000_e245", "999722"));
        assertSame(VehicleProfile.Model.EX5_EMI, VehicleProfile.detectModel("Geely EX5", "antora1000_p145_eu", "999722"));
    }

    @Test public void aModelNameRecognizesTheFamilyAndOnlyHardwareEvidenceOpensOldDx11Channels() throws Exception {
        VehicleProfile.Identification family = VehicleProfile.identify("", "", "领克 08 EM-P");
        VehicleProfile.applyIdentity(family);
        assertSame(VehicleProfile.Model.LYNK_08, VehicleProfile.detectedModel());
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.route());
        assertFalse(VehicleProfile.becmSohReadable());
        assertEquals("VHAL INFO_MODEL", new org.json.JSONObject(VehicleProfile.json()).getString("modelSource"));
        VehicleProfile.applyIdentity(VehicleProfile.identify("", "", " DX11 "));
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.route());
        VehicleProfile.applyIdentity(family);
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.route());
        VehicleProfile.setManual(VehicleProfile.Model.EX5);
        VehicleProfile.applyIdentity(VehicleProfile.identify("", "", "se1000_dx11_slave"));
        assertSame(VehicleProfile.Model.EX5, VehicleProfile.model());
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.route());
        VehicleProfile.setManual(null);
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.route());
    }

    @Test public void existingPackagesKeepTheirHistoryWhenTheSharedReaderSelectsTheirOriginalProtocol() {
        assertEquals("battery-history", BatteryDataHub.historyFolder(VehicleProfile.Route.E245, "com.catfish.battery"));
        assertEquals("battery-history-dx11", BatteryDataHub.historyFolder(VehicleProfile.Route.DX11, "com.catfish.battery"));
        assertEquals("battery-history-e22h", BatteryDataHub.historyFolder(VehicleProfile.Route.E22H, "com.catfish.battery"));
        assertEquals("battery-history", BatteryDataHub.historyFolder(VehicleProfile.Route.DX11, "com.catfish.battery.lynk08"));
        assertEquals("battery-history-e245", BatteryDataHub.historyFolder(VehicleProfile.Route.E245, "com.catfish.battery.lynk08"));
        assertEquals("battery-history-unmatched", BatteryDataHub.historyFolder(VehicleProfile.Route.UNMATCHED, "com.catfish.battery"));
    }

    @Test public void geomeXingyuanE22hUsesIsolatedCapiRouteWithoutMatchingOtherIhu801gBuilds() {
        VehicleProfile.Identification car = VehicleProfile.identify("E22H___7", "IHU801G", null);
        assertSame(VehicleProfile.Model.XINGYUAN, car.model);
        assertEquals("Build.MODEL", car.source);
        assertSame(VehicleProfile.Model.XINGYUAN, VehicleProfile.detectModel("E22H___5", "IHU801G", null));
        assertSame(VehicleProfile.Model.XINGYUAN, VehicleProfile.detectModel("E22H___4", "IHU801G", null));
        assertSame(VehicleProfile.Model.XINGYUAN, VehicleProfile.detectModel("E22H", "IHU801G", null));
        // E22H-B1 aligns with EX2/E245, never this ECARX E02 CAPI route; generic IHU801G and overseas EX2 stay isolated
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E22H-B1", "DHU650G", null));
        assertSame(VehicleProfile.Model.EX2, VehicleProfile.detectModel("E22H-B1", "antora1000_e22", null));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("IHU801G", "IHU801G", null));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E22", "IHU801G", null));
        assertSame(VehicleProfile.Model.EX2, VehicleProfile.detectModel("EX2", "IHU801G", null));

        VehicleProfile.applyIdentity(car);
        assertSame(VehicleProfile.Route.E22H, VehicleProfile.route());
        assertTrue(VehicleProfile.usesE22hCapiSignals());
        assertFalse(VehicleProfile.hasNativeGrpcStreams());
        assertFalse(VehicleProfile.usesE245Protocols());
        assertFalse(VehicleProfile.usesLynk08Signals());
        assertTrue(VehicleProfile.hasVerifiedCurrentDirection());
        assertTrue(VehicleProfile.showsPackSchematic());
        assertTrue(VehicleProfile.bmsDetailNotReported());
        assertTrue(VehicleProfile.hidesUnavailableReadings());
        assertTrue(VehicleProfile.lvSocNotReported());
        assertTrue(VehicleProfile.thermalPowerNotReported());
        assertFalse(VehicleProfile.hasCombustionEngine());
        assertFalse(VehicleProfile.becmSohReadable());
        assertFalse(VehicleProfile.refinesOdometerBySpeed());
        assertEquals("Geome Xingyuan", VehicleProfile.title());
        I18n.setZh(true);
        assertEquals("银河星愿", VehicleProfile.title());

        // Manual override away from E22H never opens E245 channels on E22H hardware
        VehicleProfile.setManual(VehicleProfile.Model.EX5);
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.route());
        assertFalse(VehicleProfile.usesE245Protocols());
        VehicleProfile.setManual(null);
        assertSame(VehicleProfile.Route.E22H, VehicleProfile.route());
    }

    @Test public void detectedNmcRetainsNominalEnergyWithoutUsingLfpCellThresholds() throws Exception {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        VehicleProfile.observeCellMax(4.05);
        VehicleProfile.observeCells(100);
        VehicleProfile.observeCapacity(100);
        assertTrue(VehicleProfile.nmcPack());
        assertFalse(VehicleProfile.hasLfpReference());
        assertFalse(CellsModel.cellBad(4050));
        assertEquals(36.5, new org.json.JSONObject(VehicleProfile.json()).getDouble("kwh"), 0.001);
        VehicleProfile.setManual(VehicleProfile.Model.LYNK_08);
        assertFalse(VehicleProfile.nmcPack());
        assertTrue(Double.isNaN(VehicleProfile.energyKwh()));
    }

    @Test public void thePackComesFromTheBmsAlone() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertEquals(118, VehicleProfile.cellCount()); // EX5 drawing until the BMS reports
        assertEquals("Galaxy E5", VehicleProfile.title());
        assertTrue(Double.isNaN(VehicleProfile.whPerSoc()));
        VehicleProfile.observeCells(116);
        VehicleProfile.observeCapacity(133.5);
        assertEquals(116, VehicleProfile.cellCount());
        assertEquals(49.55, VehicleProfile.energyKwh(), .01); // 116 x 133.5 Ah x 3.2 V; published: 49.52
        assertTrue(Double.isNaN(VehicleProfile.whPerSoc())); // the nominal figure never drives the energy
        VehicleProfile.observeUsableEnergy(43_200);
        assertEquals(432, VehicleProfile.whPerSoc(), 0);
        assertEquals("Galaxy E5", VehicleProfile.title()); // the name only: the rated range is no subtitle
        I18n.setZh(true);
        assertEquals("116 串 · 133.5 Ah · 标称 49.6 kWh", VehicleProfile.packSummary());
        assertTrue(VehicleProfile.json().contains("\"kwh\":49.56"));
    }

    @Test public void theRatedRangeIsEstimatedFromTheCarAlone() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        VehicleProfile.observeCells(116);
        VehicleProfile.observeCapacity(133.5);
        assertEquals(0, VehicleProfile.ratedRangeKm()); // no published figure: nothing until the car's readings
        assertTrue(VehicleProfile.json().contains("\"ratedKm\":null"));
        long now = System.currentTimeMillis();
        for (int soc = 40; soc <= 60; soc += 5) VehicleProfile.observeRatedRemain(soc, 4.4 * soc, now);
        assertEquals(440, VehicleProfile.ratedRangeKm());
        assertEquals(440, VehicleProfile.ratedKmPer100Soc(), 1e-6);
        assertTrue(VehicleProfile.json().contains("\"ratedKm\":440"));
    }

    @Test public void sensorsComeFromTheirCountThenTheHighestNumber() {
        assertEquals(12, VehicleProfile.sensorCount());
        VehicleProfile.observeSensorNumber(9);
        VehicleProfile.observeSensorNumber(4);
        assertEquals(9, VehicleProfile.sensorCount());
        VehicleProfile.observeSensorCount(8);
        assertEquals(8, VehicleProfile.sensorCount());
    }

    @Test public void dx11ScopesObservationsAndKeepsCapacitySeparateFromAvailableEnergy() throws Exception {
        assertSame(VehicleProfile.Model.LYNK_08, VehicleProfile.detectModel("DX11", "", null));
        assertSame(VehicleProfile.Model.LYNK_08, VehicleProfile.detectModel("", "DX11", null));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("DX110", "p199", null));
        VehicleProfile.setDetectedModel(VehicleProfile.Model.EX5);
        VehicleProfile.observeCells(116);
        VehicleProfile.observeUsableEnergy(42_000);
        VehicleProfile.observeSocWindow(3, 100);
        VehicleProfile.setManual(VehicleProfile.Model.LYNK_08);
        assertTrue(VehicleProfile.usesLynk08Signals());
        assertFalse(VehicleProfile.becmSohReadable());
        assertEquals(0, VehicleProfile.cellCount());
        assertEquals(0, VehicleProfile.sensorCount());
        assertEquals(0, VehicleProfile.usableWh());
        assertTrue(Double.isNaN(VehicleProfile.displaySoc(70)));
        VehicleProfile.observeNominalWh(36_500);
        assertEquals("Reported pack capacity 36.5 kWh", VehicleProfile.packSummary());
        assertEquals(36.5, VehicleProfile.energyKwh(), .001);
        assertTrue(new org.json.JSONObject(VehicleProfile.json()).isNull("kwh"));
        assertTrue(Double.isNaN(VehicleProfile.whPerSoc()));
        VehicleProfile.observeCells(101);
        VehicleProfile.observeCapacity(90);
        assertTrue(Double.isNaN(VehicleProfile.nominalKwh(101, 90)));
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        VehicleProfile.setManual(VehicleProfile.Model.EX5);
        assertFalse(VehicleProfile.usesE245Protocols());
        assertFalse(VehicleProfile.becmSohReadable());
        assertTrue(Double.isNaN(VehicleProfile.energyKwh()));
    }

    @Test public void dx11ShowsVerifiedFlowAndSchematicWithoutEx5CellOrLfpAssumptions() throws Exception {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        assertTrue(VehicleProfile.hasVerifiedCurrentDirection());
        assertTrue(VehicleProfile.showsPackSchematic());
        assertFalse(VehicleProfile.hasEx5PackDrawing());
        org.json.JSONObject live = new org.json.JSONObject().put("streamConnected", true)
                .put("battVoltageV", 385).put("battCurrentA", 1.0).put("dcdcOn", true)
                .put("dcdcW", 300).put("lvBatteryV", 14.0).put("dcdcLoA", 21.5)
                .put("vehicle", new org.json.JSONObject().put("ah", 113.0).put("reportedKwh", 43.48));
        SchematicData view = new SchematicData(live);
        assertEquals("385 W OUT", view.packPower);
        assertTrue(view.hvOn);
        assertFalse(view.charging);
        assertEquals("In use", view.powerState);
        assertEquals("400 V", view.packTag);
        assertEquals("300 W", view.dcInPower);
        assertEquals("ZCU report", view.dcInVA);
        assertEquals("", view.dcEfficiency);
        assertEquals(0, view.cells.length);
        assertEquals(0, view.temperatures.length);
        assertEquals("-- sensors", StatusFacts.from(live).sensorCount);
        assertEquals("113.0 Ah", StatusFacts.from(live).nominalNote);
        assertTrue(CellsModel.from(live).modules.isEmpty());

        org.json.JSONObject dc = new org.json.JSONObject().put("streamConnected", true)
                .put("battVoltageV", 360).put("battCurrentA", -10)
                .put("flow", new org.json.JSONObject().put("dx11ChargingKind", "dc"));
        SchematicData charge = new SchematicData(dc);
        assertTrue(charge.charging);
        assertEquals("Charging", charge.powerState);
        assertEquals(SchematicReadings.INLET_DC, charge.inlet);
        assertEquals("DC", charge.inletName);
        assertEquals("3.6 kW", charge.chargePower);

        live.put("expectedCellTempCount", 12);
        assertFalse(new SchematicData(live).namedSensors);
        assertEquals("S1", CellsModel.from(live).sensors.get(0).label);
        assertEquals(CellsModel.GOOD, CellsModel.cellBand(3800, 3800));
        assertEquals(SchematicReadings.Band.GOOD, SchematicReadings.cellBand(3800, 3800));
    }

    @Test public void anEmiIsToldApartByItsPlatform() {
        assertSame(VehicleProfile.Model.EX5_EMI, VehicleProfile.detectModel("Geely EX5", "antora1000_p145_eu", null));
    }

    @Test public void modulesSplitLikeTheEx5Drawing() {
        assertArrayEquals(new int[]{30, 30, 29, 29}, VehicleProfile.modules(118));
        assertArrayEquals(new int[]{1, 31, 61, 90}, VehicleProfile.moduleStarts(118));
        assertArrayEquals(new int[]{29, 29, 29, 29}, VehicleProfile.modules(116));
        assertArrayEquals(new int[]{34, 34, 33, 33}, VehicleProfile.modules(134));
        assertEquals(134, SchematicGeometry.solids(134).size() - 1);
        assertEquals(116, SchematicGeometry.solids(116).size() - 1);
    }

    @Test public void aZeroPackEnergyWithAChargeIsNotReported() {
        assertNull(VehicleBatteryReader.packEnergy(0d, 75d));
        assertEquals(0d, VehicleBatteryReader.packEnergy(0d, 0.5d), 0);
        assertEquals(41000d, VehicleBatteryReader.packEnergy(41000d, 75d), 0);
        assertNull(VehicleBatteryReader.estimatedEnergyWh(75d)); // no BMS window seen yet
        VehicleProfile.observeUsableEnergy(43_200);
        assertEquals(32_400, VehicleBatteryReader.estimatedEnergyWh(75d), 0.5);
        VehicleProfile.observeUsableEnergy(500); // implausible: ignored
        assertEquals(432, VehicleProfile.whPerSoc(), 0);
    }
}
