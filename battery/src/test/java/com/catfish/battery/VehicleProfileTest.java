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
