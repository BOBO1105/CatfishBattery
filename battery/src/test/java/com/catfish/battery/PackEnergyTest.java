package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Test;

public class PackEnergyTest {
    @After public void clean() { PackEnergy.setLatest(null); VehicleProfile.reset(); }

    private static byte[] hex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    private static CanSpiDecoder.Snapshot snapshot(String f286, String f298, String f293) {
        List<CanSpiDecoder.Frame> frames = new ArrayList<>();
        if (f286 != null) frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x286, hex(f286)));
        if (f298 != null) frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x298, hex(f298)));
        if (f293 != null) frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x293, hex(f293)));
        return new CanSpiDecoder.Snapshot(1000, frames);
    }

    @Test public void decodesTheGalaxyE5Frames() {
        // PropulsionCAN data bytes from the Galaxy E5 (440 km) on 2026-12-01, BMS SOC 60.85 %
        PackEnergy.Reading r = PackEnergy.decode(snapshot("a51ffff800100101", "0018000010002351", "203cdfd0191f6cbf"), 1000);
        assertEquals(26_220, r.leftWh, 0);
        assertEquals(16_980, r.roomWh, 0);
        assertEquals(43_200, r.usableWh(), 0);
        assertEquals(95.5, r.sohPct, 0);
        assertEquals(60.7, 100 * r.leftWh / r.usableWh(), 0.1); // matches the BMS SOC
        assertTrue(r.fresh(1000 + PackEnergy.FRESH_MS));
    }

    @Test public void missingOrInvalidFramesGiveNothing() {
        assertNull(PackEnergy.decode(null, 0));
        assertNull(PackEnergy.decode(snapshot("a51ffff800100101", null, null), 0)); // no 0x298
        assertNull(PackEnergy.decode(snapshot("1fffffff00000000", "001f0000100023ff", null), 0)); // 8191 = invalid
        assertNull(PackEnergy.decode(snapshot("0000000000000000", "0000000000000000", null), 0)); // empty pack window
    }

    @Test public void historyRowsRoundTrip() {
        PackEnergy.Entry e = PackEnergy.parse(PackEnergy.row(new PackEnergy.Entry(1764550000000L, 43_200, 60.9)));
        assertEquals(43_200, e.usableWh, 0);
        assertEquals(60.9, e.soc, 0);
        assertNull(PackEnergy.parse("ts,usable_wh,soc"));
    }

    @Test public void aRestartInTheSameParkDoesNotAddAPoint() {
        PackEnergy.Entry last = new PackEnergy.Entry(1_000_000L, 43_200, 60);
        assertTrue(PackEnergy.shouldRecord(null, 0));
        org.junit.Assert.assertFalse(PackEnergy.shouldRecord(last, 1_000_000L + 10 * 60_000L));
        assertTrue(PackEnergy.shouldRecord(last, 1_000_000L + PackEnergy.MIN_GAP_MS));
    }

    @Test public void decodesPowerFadeAndCumulativeThroughputOnGalaxyE5() {
        // Real Galaxy E5 (5562, 49,478 km) canspi frames:
        // 0x301: 0680000000000800 -> HvBattPwrCdn = 3.0 %
        // 0x499: 0537c00000369e08 -> HvBattCap = 133.5 Ah, TotChrgCap = 35,794.00 Ah -> 268.1 cycles
        // 0x341: 8800180000d76888 -> TotChrgEgy = 14,117,000 Wh (14,117.0 kWh)
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        List<CanSpiDecoder.Frame> frames = new ArrayList<>();
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x286, hex("a51ffff800100101")));
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x298, hex("0018000010002351")));
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x293, hex("203cdfd0191f6cbf")));
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x301, hex("0680000000000800")));
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x499, hex("0537c00000369e08")));
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x341, hex("8800180000d76888")));
        long now = 10_000L;
        CanSpiDecoder.Snapshot snap = new CanSpiDecoder.Snapshot(now, frames);
        try {
            PackEnergy.acceptNative(snap, now);
            assertEquals(3.0, PackEnergy.sohPowerPct(now), 1e-6);
            assertEquals("CAN 0x301 HvBattPwrCdn", PackEnergy.sohPowerSource(now));
            assertEquals(35_794.0, PackEnergy.totChrgCapAh(now), 1e-6);
            assertEquals(14_117_000.0, PackEnergy.totChrgEgyWh(now), 1e-6);
            assertEquals(268.1, PackEnergy.equivCycles(PackEnergy.totDchaCapAh(now), PackEnergy.totChrgCapAh(now), 133.5), 1e-6);
            // Zero and all-ones sentinels are rejected
            assertTrue(Double.isNaN(PackEnergy.equivCycles(0, 0, 133.5)));
            assertTrue(Double.isNaN(PackEnergy.equivCycles(Double.NaN, 35_794.0, 0)));
        } finally {
            PackEnergy.clearNative();
        }
    }
}
