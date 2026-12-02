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
}
