package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.TimeZone;

import org.json.JSONObject;
import org.junit.Test;

/** Facts rows and Pack header counters from BatteryDataHub.dataJson() and settingsJson(). */
public class StatusFactsTest {
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    private static StatusFacts facts(String data, String settings) throws Exception {
        return StatusFacts.from(new JSONObject(data));
    }

    @Test
    public void offlineSnapshotShowsDashesNotZeros() throws Exception {
        StatusFacts f = facts("{\"streamConnected\":false,\"cells\":[]}", null);
        assertEquals("--", f.cellMax);
        assertEquals("--", f.cellMin);
        assertEquals("--", f.cellDelta);
        assertEquals(StatusFormat.GOOD, f.deltaLevel);
        assertEquals("--", f.tempMax);
        assertEquals("--", f.tempMin);
        assertEquals("--", f.tempSpread);
        assertEquals("--", f.cellMaxNote); // a note line even without data, so the row keeps its height
        assertEquals("--", f.tempSpreadNote);
        assertEquals("--", f.nominal);
        assertEquals("--", f.usable);
        assertEquals("--", f.remaining);
        assertEquals("--", f.usableNote); // a note line even without data
        assertTrue(Double.isNaN(f.remainingShare));
        assertEquals("0/118 cells", f.cellCount);
        assertEquals("0/12 sensors", f.sensorCount);
        assertEquals("--", f.legendVmin);
        assertEquals("--", f.legendTmax);
    }

    @Test
    public void cellExtremesComeFromTheSamples() throws Exception {
        StatusFacts f = facts("{\"streamConnected\":true,\"cellMaxV\":3.9,\"cellMinV\":3.1,\"cells\":["
                + "{\"cell\":1,\"millivolts\":3700},{\"cell\":2,\"millivolts\":3725},{\"cell\":3,\"millivolts\":3690},"
                + "{\"cell\":200,\"millivolts\":1},{\"cell\":4,\"millivolts\":9000}]}", null);
        assertEquals("3725 mV", f.cellMax);
        assertEquals("3690 mV", f.cellMin);
        assertEquals("35 mV", f.cellDelta);
        assertEquals(StatusFormat.WARN, f.deltaLevel);
        assertEquals("Cell 2", f.cellMaxNote);
        assertEquals("Cell 3", f.cellMinNote);
        assertEquals("3 cells", f.cellDeltaNote);
        assertEquals("3/118 cells", f.cellCount);
        assertEquals("3690 mV", f.legendVmin);
        assertEquals("3725 mV", f.legendVmax);
    }

    @Test
    public void cellExtremesFallBackToTheBmsMaxMinWhileLive() throws Exception {
        StatusFacts f = facts("{\"streamConnected\":true,\"cellMaxV\":3.712,\"cellMinV\":3.65,\"cells\":[]}", null);
        assertEquals("3712 mV", f.cellMax);
        assertEquals("3650 mV", f.cellMin);
        assertEquals("62 mV", f.cellDelta);
        assertEquals(StatusFormat.DANGER, f.deltaLevel);
        assertEquals("BMS", f.cellMaxNote); // the BMS's own max / min: no cell number to name
        assertEquals("BMS", f.cellDeltaNote);
        f = facts("{\"streamConnected\":false,\"cellMaxV\":3.712,\"cellMinV\":3.65,\"cells\":[]}", null);
        assertEquals("--", f.cellMax);
    }

    @Test
    public void sensorsOnlyWhileLive() throws Exception {
        String temps = "\"cellTemps\":[{\"sensor\":1,\"tempC\":31},{\"sensor\":5,\"tempC\":27},{\"sensor\":13,\"tempC\":20}]";
        StatusFacts f = facts("{\"streamConnected\":true,\"cells\":[]," + temps + "}", null);
        assertEquals("31 \u00b0C", f.tempMax);
        assertEquals("27 \u00b0C", f.tempMin);
        assertEquals("4 \u00b0C", f.tempSpread);
        assertEquals("Sensor 1", f.tempMaxNote);
        assertEquals("Sensor 5", f.tempMinNote);
        assertEquals("2 sensors", f.tempSpreadNote);
        assertEquals("2/12 sensors", f.sensorCount);
        assertEquals("27 \u00b0C", f.legendTmin);
        f = facts("{\"streamConnected\":false,\"cells\":[]," + temps + "}", null);
        assertEquals("--", f.tempMax);
        assertEquals("0/12 sensors", f.sensorCount);
    }




    @Test
    public void capacityComesFromTheBmsWindowAndThePack() throws Exception {
        // the Galaxy E5 on 2026-12-01: 49.56 kWh nominal, window 26,220 + 16,980 Wh, SOH 95.5 %
        String data = "{\"streamConnected\":true,\"cells\":[],\"energyWh\":26220,\"vehicle\":{\"kwh\":49.56,\"ah\":133.5,\"seenCells\":116},"
                + "\"bms\":{\"leftWh\":26220,\"roomWh\":16980,\"sohPct\":95.5}}";
        StatusFacts f = facts(data, null);
        assertEquals("49.6 kWh", f.nominal);
        assertEquals("116 cells × 133.5 Ah", f.nominalNote);
        assertEquals("43.2 kWh", f.usable);
        assertEquals("87 % of nominal · SOH 95.5 %", f.usableNote);
        assertEquals("26.2 kWh", f.remaining);
        assertEquals("61 % of usable", f.remainingNote);
        assertEquals(26.22 / 49.56, f.remainingShare, 1e-4);
        assertEquals(16.98 / 49.56, f.usedShare, 1e-4);
        assertEquals((49.56 - 43.2) / 49.56, f.lossShare, 1e-4);
        // no BMS frames: the window saved before and the estimate, marked in the caption without an "≈" prefix
        StatusFacts g = facts("{\"streamConnected\":true,\"cells\":[],\"energyEstWh\":10100,\"vehicle\":{\"kwh\":49.56,\"usableWh\":43200}}", null);
        assertEquals("10.1 kWh", g.remaining);
        assertEquals("23 % of usable · estimate", g.remainingNote);
        assertEquals(false, g.hybridSummary);
    }

    @Test
    public void hybridSummaryFillsLiveVehicleFactsWhenCellBusAbsent() throws Exception {
        String data = "{\"streamConnected\":true,\"rangeKm\":176,\"cells\":[],\"cellTemps\":[],"
                + "\"signals\":{\"ODOMETER\":{\"v\":73247,\"src\":\"VHAL\"}},"
                + "\"hybrid\":{\"combinedRangeKm\":342,\"fuelRangeKm\":164,\"fuelPct\":18,"
                + "\"tripAvgElc\":17.8,\"tripAvgFuel\":0.1,\"cabinTempC\":27.1,\"ambientTempC\":19.0,"
                + "\"tirePressureFl\":2.6,\"tirePressureFr\":2.5,\"tirePressureRl\":2.6,\"tirePressureRr\":2.6,"
                + "\"maintenanceKm\":12491,\"maintenanceDays\":331,\"driveMode\":16,\"hybridBatteryMode\":3,"
                + "\"regenLevel\":1,\"engineRpm\":0,\"engineMileageKm\":9954,\"fuelSavedL\":47.6,"
                + "\"energyDrivingPct\":89,\"energyClimatePct\":4,\"energyBatteryPct\":1,\"energyOtherPct\":6,"
                + "\"thermalRunaway\":0,\"batteryWarning\":1}}";
        StatusFacts f = facts(data, null);
        assertTrue(f.hybridSummary);
        assertEquals("Standard \u00b7 Force charge", f.hyBadgeTop);
        assertEquals("17.8 kWh/100km", f.hyBadgeBottom);
        assertEquals("342 km", f.hyVal[0]);
        assertEquals("18 %", f.hyVal[1]);
        assertEquals("17.8", f.hyVal[2]);
        assertEquals("27\u00b0 / 19\u00b0", f.hyVal[3]);
        assertEquals("2.6 / 2.5", f.hyVal[4]);
        assertEquals("12491 km", f.hyVal[5]);
        assertTrue(f.hyLegendLeft.contains("86.4"));
        assertTrue(f.hyLegendLeft.contains("47.6"));
        assertTrue(f.hyLegendMid.contains("89%"));
        assertTrue(!f.hyNote[1].contains("rpm"));     // engine off: no "0 rpm"
        // the car's dead 0.0 L fuel saving is not shown; a running engine's speed is
        StatusFacts g = facts(data.replace("\"fuelSavedL\":47.6", "\"fuelSavedL\":0.0").replace("\"engineRpm\":0", "\"engineRpm\":1450"), null);
        assertTrue(!g.hyLegendLeft.contains("0.0"));
        assertTrue(g.hyNote[1].contains("1450 rpm"));
    }
}
