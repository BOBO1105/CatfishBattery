package com.catfish.battery;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** Wire-format decoders behind the web console battery pages (ApvpBatteryStream, VehicleBatteryReader). */
public class BatteryStreamTest {
    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
    private static final class Capture implements ApvpBatteryStream.Listener {
        final Map<Integer, Double> scalars = new HashMap<>();
        int[] cells, temps;
        @Override public void scalar(int id, double value) { scalars.put(id, value); }
        @Override public void cells(int[] payload) { cells = payload; }
        @Override public void cellTemps(int[] payload) { temps = payload; }
        @Override public void cellTemp(int sensor, int tempC) { }
        @Override public void connected(boolean connected) { }
    }

    @Test
    public void decodesFloatSignalByIdAndName() {
        Capture c = new Capture();
        // Signal{identity{id=308282803 name="HvBattUDc"} float(field 5)=391.5}
        ApvpBatteryStream.decodeSignal(hex("0a1108b38b80930112094876426174745544632d00c0c343"), c);
        assertEquals(391.5, c.scalars.get(308282803), 1e-6);
    }

    @Test
    public void decodesIntegerSignalsAsZigzag() {
        Capture c = new Capture();
        // bytes captured on the car while DC charging: DCChrgnHndlSts [06] = 3 ConnectedWithPower, HvCabinThermPwrCns [80 0a] = 640 W
        ApvpBatteryStream.decodeSignal(hex("0a1608ad8b809201120e4443436872676e486e646c5374731a0106"), c);
        ApvpBatteryStream.decodeSignal(hex("0a1a08e38380920112124876436162696e546865726d507772436e731a02800a"), c);
        assertEquals(3d, c.scalars.get(306185645), 0d);
        assertEquals(640d, c.scalars.get(306184675), 0d);
        assertEquals(Long.valueOf(-1), ApvpBatteryStream.zigzag(1L));
    }

    @Test
    public void matchesFirmware13ShiftedIdByName() {
        Capture c = new Capture();
        // Firmware 1.3 answers the HvBattUDc subscription as id 308282804; the value lands under the requested id.
        ApvpBatteryStream.decodeSignal(hex("0a1108b48b80930112094876426174745544632d00c0c343"), c);
        assertEquals(391.5, c.scalars.get(308282803), 1e-6);
        assertEquals(1, c.scalars.size());
    }

    @Test
    public void rejectsSignalWithWrongIdentity() {
        Capture c = new Capture();
        ApvpBatteryStream.decodeSignal(hex("0a0208012a0400c0c343"), c);
        assertTrue(c.scalars.isEmpty());
    }

    @Test
    public void rejectsTruncatedUpdate() {
        try { ApvpBatteryStream.decodeUpdate(new byte[]{10, 127, 0}, new Capture()); fail("truncation accepted"); }
        catch (IllegalArgumentException expected) { }
    }

    @Test
    public void decodesCellRecordsAndSkipsInvalidOnes() {
        // valid, frame, frames (= cells + 3), number, high, low: 3.700 V = 3700 mV << 3 = 0x73A0
        // frame 9 is cell 7; an invalid record, a number that does not match its frame and a 2nd max record are skipped
        int[] raw = {1, 9, 121, 7, 0x73, 0xA0, 0, 10, 121, 8, 0x73, 0xA0, 1, 11, 121, 4, 0x73, 0xA0, 1, 1, 121, 61, 0x66, 0x98};
        List<VehicleBatteryReader.CellSample> cells = VehicleBatteryReader.decodeCellSamples(raw);
        assertEquals(1, cells.size());
        assertEquals(7, cells.get(0).cell);
        assertEquals(3700, cells.get(0).millivolts);
        assertEquals(118, VehicleBatteryReader.decodeCells(raw).cellCount);
    }

    @Test
    public void decodesGalaxyE5FramesFromTheFleetLogs() {
        // Galaxy E5 530 km (118 cells): frame 0 = cell count + pack voltage, 1 = highest cell 61, 2 = lowest, 3.. = cells
        int[] e530 = {1, 0, 121, 118, 120, 240, 1, 1, 121, 61, 102, 152, 1, 119, 121, 117, 102, 144, 1, 120, 121, 118, 102, 152};
        VehicleBatteryReader.DecodedCells d = VehicleBatteryReader.decodeCells(e530);
        assertEquals(118, d.cellCount);
        assertEquals(2, d.cells.size());
        assertEquals(117, d.cells.get(0).cell); // the last two cells, lost before 1.7
        assertEquals(118, d.cells.get(1).cell);
        assertEquals(3283, d.cells.get(1).millivolts);
        // 440 km (116 cells) and 610 km (134 cells): the frame count alone gives the pack
        assertEquals(116, VehicleBatteryReader.decodeCells(new int[]{1, 6, 119, 4, 102, 104, 1, 7, 119, 5, 102, 104,
                1, 8, 119, 6, 102, 104, 0, 0, 0, 0, 0, 0}).cellCount);
        VehicleBatteryReader.DecodedCells e610 = VehicleBatteryReader.decodeCells(new int[]{1, 96, 137, 94, 104, 8,
                1, 97, 137, 95, 104, 8, 1, 98, 137, 96, 104, 8, 0, 0, 0, 0, 0, 0});
        assertEquals(134, e610.cellCount);
        assertEquals(94, e610.cells.get(0).cell);
        assertEquals(3329, e610.cells.get(0).millivolts);
    }

    @Test
    public void decodesCellTemperatureWithOffset() {
        assertArrayEquals(new int[]{5, 31}, VehicleBatteryReader.decodeCellTemp(new int[]{1, 71, 5, 0, 0, 0}));
        assertNull(VehicleBatteryReader.decodeCellTemp(new int[]{0, 71, 5, 0, 0, 0}));
        assertNull(VehicleBatteryReader.decodeCellTemp(new int[]{1, 71, VehicleProfile.MAX_SENSORS + 1, 0, 0, 0}));
    }

    @Test
    public void parsesRangeProbeIncludingUnavailableStatus() {
        double[] ok = VehicleBatteryReader.parseRangeProbe("Property 11600308 status: 2 floatValues: [451.0]");
        // the CarPropertyManager probe formats its reading the same way
        assertEquals(334.0, VehicleBatteryReader.parseRangeProbe(SohRecorder.rangeText(2, 334f))[1], 0);
        assertTrue(Double.isNaN(VehicleBatteryReader.parseRangeProbe(SohRecorder.rangeText(3, 334f))[1]));
        assertEquals(2, (int) ok[0]);
        assertEquals(451.0, ok[1], 1e-6);
        assertTrue(Double.isNaN(VehicleBatteryReader.parseRangeProbe("garbage")[1]));
        assertTrue(Double.isNaN(VehicleBatteryReader.parseRangeProbe("status: 0 floatValues: [9999.0]")[1]));
    }
}
