package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

public class DataSheetTest {
    @After public void clean() { VehicleProfile.reset(); PackEnergy.setLatest(null); I18n.setZh(false); }

    private static DataSheet.Row find(List<DataSheet.Row> rows, String item) {
        for (DataSheet.Row r : rows) if (r.item.equals(item)) return r;
        throw new AssertionError("no row " + item);
    }

    @Test public void theClusterSocIsTheBmsSocInsideItsWindow() {
        VehicleProfile.observeSocWindow(3, 100);
        // Galaxy E5, 2026-12-01: BMS 60.85 % = cluster 60, 97.9 % = 98, 23.4 % = 21 (owner's screen)
        assertEquals(59.64, VehicleProfile.displaySoc(60.85), 0.01);
        assertEquals(98, Math.round(VehicleProfile.displaySoc(97.9)));
        assertEquals(21, Math.round(VehicleProfile.displaySoc(23.4)));
        assertEquals(0, VehicleProfile.displaySoc(2), 0);
        VehicleProfile.reset();
        assertTrue(Double.isNaN(VehicleProfile.displaySoc(50))); // no window seen: the car's own figure is used instead
    }

    @Test public void theSocWindowComesFromFrame0x293() {
        List<CanSpiDecoder.Frame> frames = new ArrayList<>();
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x293, new byte[] {
                0x20, 0x3c, (byte) 0xdf, (byte) 0xd0, 0x19, 0x1f, 0x6c, (byte) 0xbf })); // from the car, 2026-12-01
        double[] w = PackEnergy.socWindow(new CanSpiDecoder.Snapshot(0, frames));
        assertEquals(3, w[0], 0);
        assertEquals(100, w[1], 0);
        assertEquals(null, PackEnergy.socWindow(new CanSpiDecoder.Snapshot(0, new ArrayList<>())));
    }

    @Test public void rowsExplainEachValueAndExportAsCsv() throws Exception {
        JSONObject d = new JSONObject("{\"battVoltageV\":376.5,\"battCurrentA\":2.1,\"lvBatteryV\":13.6,\"dcdcHiA\":1.3,\"dcdcLoA\":29.8,"
                + "\"dcdcW\":460,\"socRaw\":100,\"energyWh\":10100,\"dcdcOn\":true,"
                + "\"signals\":{\"SOC_BMS\":{\"v\":23.4,\"src\":\"APVP HvBattSoc\"},\"SOC_DISPLAY\":{\"v\":21.03,\"src\":\"x\"},\"SPEED\":{\"v\":74.38,\"src\":\"VHAL\"}},"
                + "\"bms\":{\"leftWh\":10100,\"roomWh\":33100,\"sohPct\":95.5,\"ageMs\":20000},\"vehicle\":{\"kwh\":49.56,\"seenCells\":116},"
                + "\"cells\":[{\"cell\":1,\"millivolts\":3290}],\"cellTemps\":[{\"sensor\":1,\"tempC\":14}]}");
        List<DataSheet.Row> rows = DataSheet.rows(d, false);
        assertEquals("21.0 %", find(rows, "Displayed SOC").value);
        assertEquals("23.40 %", find(rows, "BMS SOC").value);
        assertEquals("489 W", find(rows, "HV side power").value);       // 376.5 V x 1.3 A
        assertEquals("405 W", find(rows, "12 V side power").value);     // 13.6 V x 29.8 A
        assertEquals("43.20 kWh", find(rows, "Usable energy").value);   // 10.1 + 33.1
        assertEquals("87.2 %", find(rows, "Usable vs nominal").value);
        assertEquals("74.4 km/h", find(rows, "Speed").value);
        assertEquals(UiFormat.MISSING, find(rows, "Odometer").value);  // never made up
        int all = DataSheet.rows(d, true).size();
        assertEquals(rows.size() + 2, all); // + one cell, one sensor
        String csv = DataSheet.csv(rows, "2026-12-01 14:00:00");
        assertTrue(csv.startsWith("Exported,2026-12-01 14:00:00\nGroup,Item,Value,Source,How it is worked out\n"));
        assertTrue(csv.contains("\"Usable energy ÷ nominal: ageing (SOH), the BMS's reserve and cold all take a share\""));
    }

    @Test public void theOdometerComesFromTheZoneControllerFrame() {
        // a made-up 12,345 km written with the DBC's Motorola bit order into a zeroed 64-byte CAN FD frame
        byte[] frame = new byte[64];
        long raw = 12_345;
        int bit = CanSpiDecoder.ODOMETER.startBit;
        for (int i = CanSpiDecoder.ODOMETER.length - 1; i >= 0; i--) {
            if (((raw >> i) & 1) != 0) frame[bit / 8] |= (byte) (1 << (bit % 8));
            bit = bit % 8 == 0 ? bit + 15 : bit - 1;
        }
        List<CanSpiDecoder.Frame> frames = new ArrayList<>();
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_ZCU1, 0x160, frame));
        assertEquals(12_345, CanSpiDecoder.ODOMETER.value(new CanSpiDecoder.Snapshot(0, frames)), 0);
        frames.set(0, new CanSpiDecoder.Frame(CanSpiDecoder.BUS_PROPULSION, 0x160, frame)); // another bus: not it
        assertTrue(Double.isNaN(CanSpiDecoder.ODOMETER.value(new CanSpiDecoder.Snapshot(0, frames))));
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

    @Test public void theFineOdometerReadsTenthsAndFallsBackFrameByFrame() {
        // the owner's 49316.9 km (raw 493169), made up into zeroed frames on the buses the car forwards them on
        List<CanSpiDecoder.Frame> frames = new ArrayList<>();
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_CONNECTIVITY, 0x3C0, motorola(CanSpiDecoder.ODOMETER_HIRES, 493169)));
        assertEquals(49316.9, PackEnergy.hiResOdometer(new CanSpiDecoder.Snapshot(0, frames)), 1e-9);
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_ZCU2, 0x103, motorola(CanSpiDecoder.ODOMETER_TOT, 493170)));
        assertEquals(49317.0, PackEnergy.hiResOdometer(new CanSpiDecoder.Snapshot(0, frames)), 1e-9); // TotDstTrvld first
        frames.clear(); // neither frame forwarded in this car state: none, the 1 km value takes over
        assertTrue(Double.isNaN(PackEnergy.hiResOdometer(new CanSpiDecoder.Snapshot(0, frames))));
        frames.add(new CanSpiDecoder.Frame(CanSpiDecoder.BUS_ZCU2, 0x103, new byte[8])); // a short frame: not read
        assertTrue(Double.isNaN(PackEnergy.hiResOdometer(new CanSpiDecoder.Snapshot(0, frames))));
    }

    @Test public void theNominalCellVoltageFollowsTheChemistry() {
        VehicleProfile.reset();
        assertEquals(49.56, VehicleProfile.nominalKwh(116, 133.5), 0.01); // LFP until shown otherwise
        VehicleProfile.observeCellMax(3.65); // an LFP cell at full charge
        assertEquals(3.2, VehicleProfile.nominalCellVolts(), 0);
        VehicleProfile.observeCellMax(4.05);
        assertEquals(3.65, VehicleProfile.nominalCellVolts(), 0);
        assertEquals(116 * 133.5 * 3.65 / 1000, VehicleProfile.nominalKwh(116, 133.5), 1e-9);
        VehicleProfile.reset();
    }

    @Test public void theUsableTrendUsesMildTemperaturesOnly() {
        java.util.List<PackEnergy.Entry> rows = java.util.Arrays.asList(new PackEnergy.Entry(0, 43_300, 80, 22),
                new PackEnergy.Entry(1, 41_000, 80, 2), new PackEnergy.Entry(2, 43_200, 80, Double.NaN));
        double[][] m = HealthModel.mildOnly(rows, new double[] { 0, 10, 40 }, new double[] { 43.3, 41.0, 43.2 });
        assertEquals(2, m[0].length); // the 2 °C morning is left out of the trend
        assertEquals(40, m[0][1], 0);
        PackEnergy.Entry back = PackEnergy.parse(PackEnergy.row(new PackEnergy.Entry(5, 43_340, 85.8, 17.4)));
        assertEquals(17.4, back.tempC, 1e-9);
        assertTrue(Double.isNaN(PackEnergy.parse("5,43340,85.8").tempC)); // a row from before 1.9.2
    }

    @Test public void theRangeCardShowsEachViewsFullRangeNotTheEnergyLeft() {
        String[] values = {"269", "231", "Collecting"}, full = new String[3], notes = new String[3];
        double[] share = new double[3];
        SchematicData.rangeFulls(values, full, notes, share, 440, 391, 100, Double.NaN);
        assertEquals("440 km", full[SchematicData.RANGE_RATED_VIEW]);
        assertEquals(269 / 440d, share[SchematicData.RANGE_RATED_VIEW], 1e-9);
        assertEquals("391 km", full[SchematicData.RANGE_DYNAMIC_VIEW]);
        assertEquals("The car's figure, charged to 100 %", notes[SchematicData.RANGE_DYNAMIC_VIEW]);
        assertEquals(UiFormat.MISSING, full[SchematicData.RANGE_REAL_VIEW]);
        assertEquals("Needs 30 km of driving", notes[SchematicData.RANGE_REAL_VIEW]);
        assertTrue(Double.isNaN(share[SchematicData.RANGE_REAL_VIEW]));
        assertEquals(267, SchematicData.rangeNumber("\u2248 267"), 0);
    }
}
