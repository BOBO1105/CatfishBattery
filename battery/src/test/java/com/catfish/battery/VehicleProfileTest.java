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
    @Before @After public void clean() { VehicleProfile.reset(); I18n.setZh(false); }

    @Test public void galaxyE5IsTheE245ModelNotTheOverseasEx5() {
        assertSame(VehicleProfile.Model.GALAXY_E5, VehicleProfile.detectModel("E245", "antora1000_e245", null));
        assertSame(VehicleProfile.Model.GALAXY_E5, VehicleProfile.detectModel("", "", "999722"));
        assertSame(VehicleProfile.Model.EX5, VehicleProfile.detectModel("Geely EX5", "antora1000_e245", null));
        // other cars on the e245 platform are not the Galaxy E5
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E245-A1", "antora1000_e245", null));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("E06_E245-A2-LITE", "antora1000_e245", null));
        assertSame(VehicleProfile.Model.EX5_EMI, VehicleProfile.detectModel("x", "antora1000_p145_eu", null));
        assertSame(VehicleProfile.Model.GENERIC, VehicleProfile.detectModel("sdk_gcar", "sdk_gcar_x86", null));
    }

    @Test public void theThreeGalaxyE5PacksComeFromTheCellCount() {
        VehicleProfile.Model e5 = VehicleProfile.Model.GALAXY_E5;
        assertSame(VehicleProfile.Pack.E5_440, VehicleProfile.detectPack(e5, 116, 133.5));
        assertSame(VehicleProfile.Pack.E5_530, VehicleProfile.detectPack(e5, 118, 162.5));
        assertSame(VehicleProfile.Pack.E5_610, VehicleProfile.detectPack(e5, 134, Double.NaN));
        assertSame(VehicleProfile.Pack.EX5_60, VehicleProfile.detectPack(VehicleProfile.Model.EX5, 118, 162.5));
        assertNull(VehicleProfile.detectPack(e5, 118, 133.5)); // a capacity that does not fit is not guessed
        assertNull(VehicleProfile.detectPack(e5, 0, Double.NaN));
    }

    @Test public void liveDetectionDrivesTheDrawingAndTheTitle() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertEquals(118, VehicleProfile.cellCount()); // EX5 drawing until the BMS reports
        assertEquals("Galaxy E5", VehicleProfile.title());
        VehicleProfile.observeCells(134);
        assertEquals(134, VehicleProfile.cellCount());
        assertEquals("Galaxy E5 · 610 km", VehicleProfile.title());
        I18n.setZh(true);
        assertEquals("银河 E5 · 610 km", VehicleProfile.title());
        VehicleProfile.observeCapacity(162.5);
        assertEquals(69.68, VehicleProfile.energyKwh(), .01); // 134 x 162.5 Ah x 3.2 V: no published figure
        assertFalse(VehicleProfile.energyPublished());
        assertEquals("134 串 · 162.5 Ah · 69.7 kWh", VehicleProfile.packSummary());
    }

    @Test public void aPackNotInTheTableStillAdaptsFromTheBms() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        VehicleProfile.observeCells(126);
        VehicleProfile.observeCapacity(150);
        assertNull(VehicleProfile.pack());
        assertEquals(126, VehicleProfile.cellCount());
        assertEquals(60.48, VehicleProfile.energyKwh(), .01);
        assertEquals("Galaxy E5 · 60.5 kWh", VehicleProfile.title());
        assertEquals(60480 * VehicleProfile.USABLE / 100, VehicleProfile.whPerSoc(), .01);
        VehicleProfile.observeSensor(9);
        VehicleProfile.observeSensor(4);
        assertEquals(9, VehicleProfile.sensorCount());
        assertTrue(VehicleProfile.json().contains("\"kwh\":60.48"));
    }

    @Test public void aKnownPackKeepsItsPublishedEnergy() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.EX5);
        VehicleProfile.observeCells(118);
        VehicleProfile.observeCapacity(162.5);
        assertEquals(60.22, VehicleProfile.energyKwh(), 0);
        assertTrue(VehicleProfile.energyPublished());
        assertEquals(550, VehicleProfile.whPerSoc(), .5);
    }

    @Test public void anEmiReportingAsEx5IsToldApartByItsPack() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.EX5);
        VehicleProfile.observeCapacity(52.5);
        VehicleProfile.observeCells(112);
        assertSame(VehicleProfile.Model.EX5_EMI, VehicleProfile.model());
        assertEquals(8, VehicleProfile.sensorCount());
    }

    @Test public void modulesSplitLikeTheEx5Drawing() {
        assertArrayEquals(new int[]{30, 30, 29, 29}, VehicleProfile.modules(118));
        assertArrayEquals(new int[]{1, 31, 61, 90}, VehicleProfile.moduleStarts(118));
        assertArrayEquals(new int[]{29, 29, 29, 29}, VehicleProfile.modules(116));
        assertArrayEquals(new int[]{34, 34, 33, 33}, VehicleProfile.modules(134));
        assertEquals(134, SchematicGeometry.solids(134).size() - 1);
        assertEquals(116, SchematicGeometry.solids(116).size() - 1);
    }

    @Test public void usableEnergyPerSocFollowsThePack() {
        assertEquals(550, VehicleProfile.whPerSoc(), 0); // nothing reported yet
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        VehicleProfile.observeCells(116);
        assertEquals(452, VehicleProfile.whPerSoc(), 1); // 440 km: 49.52 kWh published
    }

    @Test public void aZeroPackEnergyWithAChargeIsNotReported() {
        assertNull(VehicleBatteryReader.packEnergy(0d, 75d));
        assertEquals(0d, VehicleBatteryReader.packEnergy(0d, 0.5d), 0);
        assertEquals(41000d, VehicleBatteryReader.packEnergy(41000d, 75d), 0);
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        VehicleProfile.observeCells(116);
        assertEquals(452 * 75, VehicleBatteryReader.estimatedEnergyWh(75d), 100);
    }
}
