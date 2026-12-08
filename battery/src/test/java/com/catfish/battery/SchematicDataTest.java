package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** The swipe card's pages: range and energy, pack power, extremes. Missing readings show "--", never 0. */
public class SchematicDataTest {
    private static JSONObject live() throws Exception {
        JSONArray cells = new JSONArray();
        for (int c = 1; c <= 118; c++) cells.put(new JSONObject().put("cell", c).put("millivolts", c == 47 ? 3312 : c == 101 ? 3297 : 3305));
        JSONArray temps = new JSONArray();
        int[] t = {33, 33, 32, 34, 30, 28, 34, 33, 33, 32, 36, 31};
        for (int s = 1; s <= 12; s++) temps.put(new JSONObject().put("sensor", s).put("tempC", t[s - 1]));
        return new JSONObject().put("streamConnected", true).put("soc", 74.5).put("rangeKm", 368).put("energyWh", 40820)
                .put("battVoltageV", 380.5).put("battCurrentA", 96.7).put("cells", cells).put("cellTemps", temps)
                .put("cellMaxV", 3.314).put("flow", new JSONObject().put("cellMaxNo", 48));
    }

    @Test public void rangePageUsesTheCarsRangeAndEnergy() throws Exception {
        SchematicData d = new SchematicData(live());
        assertEquals("368", d.rangeKm);
        assertEquals("40.8 kWh", d.energyLeft);
        assertEquals(.745, d.energyShare, 1e-9);
    }

    @Test public void powerPageSignsTheFlowAndNamesTheState() throws Exception {
        SchematicData d = new SchematicData(live());
        assertEquals(36.79, d.packKw, .01);
        assertEquals("+36.8", d.packKwText);
        assertEquals("In use", d.powerState);
        assertEquals("In use \u00b7 36.8 kW", d.loadsTitle); // the Loads card's pill: the card title already says Loads
        SchematicData regen = new SchematicData(live().put("battCurrentA", -40));
        assertEquals("\u221215.2", regen.packKwText);
        assertEquals("Regen", regen.powerState);
        SchematicData idle = new SchematicData(live().put("battCurrentA", 0.2));
        assertEquals("Idle", idle.powerState);
        assertEquals("380.5 V \u00d7 96.7 A \u00b7 36.8 kW", d.loadsPill);
        assertEquals("380.5 V \u00d7 \u221240.0 A \u00b7 Regen 15.2 kW", regen.loadsPill);
        assertEquals("380.5 V \u00b7 Idle", idle.loadsPill);
    }

    @Test public void heroShowsPowerFadeAndEquivCyclesFromBmsOrTcam() throws Exception {
        JSONObject withBms = live()
                .put("vehicle", new JSONObject().put("ah", 133.5))
                .put("bms", new JSONObject().put("sohPowerPct", 3.0).put("totChrgCapAh", 35794.0));
        SchematicData d = new SchematicData(withBms);
        assertTrue(d.showSohPower);
        assertEquals("3.0 %", d.sohPower);
        assertTrue(d.showCycles);
        assertEquals("268", d.cyclesText);

        JSONObject withTcam = live()
                .put("tcam", new JSONObject().put("sohPowerPct", 8.5).put("equivCycles", 365.5));
        SchematicData dt = new SchematicData(withTcam);
        assertTrue(dt.showSohPower);
        assertEquals("8.5 %", dt.sohPower);
        assertTrue(dt.showCycles);
        assertEquals("366", dt.cyclesText);

        // Zero SOH-P is filtered out cleanly
        JSONObject zeroPwr = live().put("bms", new JSONObject().put("sohPowerPct", 0.0));
        SchematicData dz = new SchematicData(zeroPwr);
        assertTrue(!dz.showSohPower);
        assertEquals("", dz.sohPower);
    }

    @Test public void extremesPageNamesTheCellAndTheSensors() throws Exception {
        // the highest cell is the BMS's own (HvBattVoltMaxSerlNr + CellUMax), not the first of several equal samples
        SchematicData d = new SchematicData(live());
        assertEquals(48, d.highCell);
        assertEquals("3.314 V", d.highCellV);
        SchematicData noBms = new SchematicData(live().put("flow", new JSONObject()).put("cellMaxV", JSONObject.NULL));
        assertEquals(0, noBms.highCell);
        assertEquals("--", noBms.highCellV);
        assertEquals(11, d.hotSensor);   // BMS board 36 °C
        assertEquals(6, d.coolSensor);   // coolant in 28 °C
    }

    @Test public void noDataShowsDashes() throws Exception {
        SchematicData d = new SchematicData(new JSONObject().put("streamConnected", false));
        assertEquals("--", d.rangeKm);
        assertEquals("--", d.energyLeft);
        assertTrue(Double.isNaN(d.energyShare));
        assertEquals("--", d.packKwText);
        assertEquals("", d.powerState);
        assertEquals(0, d.highCell);
        assertEquals("--", d.highCellV);
        assertEquals(0, d.hotSensor);
        assertEquals(0, d.coolSensor);
    }
}
