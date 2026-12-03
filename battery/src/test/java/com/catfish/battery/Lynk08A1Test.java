package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The 2026 Lynk & Co 08 EM-P (DX11-A1, GEEA 3.0): an E245-family data car, a plug-in hybrid (1.9.6). */
public class Lynk08A1Test {
    @Before @After public void clean() { VehicleProfile.reset(); }

    @Test public void theDx11A1ReadsTheE245PathsNotThe2023Dx11Protocol() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08_2026);
        assertSame(VehicleProfile.Route.E245, VehicleProfile.route());
        assertTrue(VehicleProfile.usesE245Protocols());
        assertFalse(VehicleProfile.usesLynk08Signals());
        assertFalse(VehicleProfile.becmSohReadable());
        assertEquals("CNY", BatterySettings.defaultCurrency);
        assertEquals("battery-history", BatteryDataHub.historyFolder(VehicleProfile.route(), "com.catfish.battery"));
        // a hand-picked 2023 "Lynk & Co 08" never opens the 2023 vendor ids on this car
        VehicleProfile.setManual(VehicleProfile.Model.LYNK_08);
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.route());
        VehicleProfile.setManual(null);
        assertSame(VehicleProfile.Route.E245, VehicleProfile.route());
    }

    @Test public void itIsAGeea3HybridButKeepsIts12VSensor() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08_2026);
        assertTrue(VehicleProfile.hasCombustionEngine());
        assertTrue(VehicleProfile.rangeRemainingIsCombined());
        assertTrue(VehicleProfile.totDistanceInZcu2Frame3F());
        assertFalse(VehicleProfile.usesEnergyDistributionThermalLoads());
        assertTrue(VehicleProfile.thermalPowerNotReported());
        assertTrue(VehicleProfile.readsE245HybridTelemetry());
        assertTrue(VehicleProfile.hidesUnavailableReadings());
        assertTrue(VehicleProfile.bmsSocIsDisplayedSoc());
        // BattSocRaw is a real 12 V SOC here (100, 97.2, 92 % in the fleet logs), unlike the Starship 7's 0
        assertFalse(VehicleProfile.lvSocNotReported());
        // cells, sensors and the CAN SOH: the Cells view and the Health page stay
        assertTrue(VehicleProfile.showsCellsView());
        assertTrue(VehicleProfile.showsHealthPage());
    }

    @Test public void theDisplayedSocIsTheBmsSocItselfOnTheHybrids() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        VehicleProfile.observeSocWindow(3, 100);
        assertEquals((60.85 - 3) / 97 * 100, VehicleProfile.displaySoc(60.85), 1e-9); // the Galaxy E5's window
        VehicleProfile.reset();
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08_2026);
        VehicleProfile.observeSocWindow(1, 100);
        assertEquals(86.65, VehicleProfile.displaySoc(86.65), 1e-9); // cluster 87 %
        assertEquals(100, VehicleProfile.displaySoc(100.2), 1e-9);
        assertTrue(Double.isNaN(VehicleProfile.displaySoc(Double.NaN)));
    }

    private static byte[] motorola(CanSpiDecoder.Signal s, long raw) {
        byte[] frame = new byte[64];
        int bit = s.startBit;
        for (int i = s.length - 1; i >= 0; i--) {
            if (((raw >> i) & 1) != 0) frame[bit / 8] |= (byte) (1 << (bit % 8));
            bit = bit % 8 == 0 ? bit + 15 : bit - 1;
        }
        return frame;
    }

    @Test public void itsOdometerIsInZcu2Frame3FAsInIts26R1U10Dbc() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08_2026);
        List<CanSpiDecoder.Frame> frames = new ArrayList<>();
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_ZCU2, 0x103, motorola(CanSpiDecoder.ODOMETER_TOT, 999999)));
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_ZCU2, 0x3F, motorola(CanSpiDecoder.ODOMETER_TOT_ZCU2_3F, 237675)));
        assertEquals(23767.5, PackEnergy.hiResOdometer(new CanSpiDecoder.Snapshot(0, frames)), 1e-9);
    }
}
