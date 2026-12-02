package com.catfish.battery;

import org.junit.Test;

import static org.junit.Assert.*;

public class Lynk08VhalTest {
    @Test public void onlyTheGlobalElectricRangeSurvivesTheDx11Snapshot() {
        Lynk08Vhal cache = new Lynk08Vhal();
        cache.update(CarSignals.EV_BATTERY_LEVEL, 0, 150000, true);
        assertFalse(cache.available());
        // RANGE_REMAINING is the combined fuel + electric range: it populates COMBINED_RANGE and never leaks into RANGE.
        cache.update(VehicleBatteryReader.RANGE_KM, 0, 526, true);
        assertFalse(cache.reading(Lynk08Vhal.Signal.RANGE).known());
        assertEquals(526, cache.reading(Lynk08Vhal.Signal.COMBINED_RANGE).v, 0);
        cache.update(Lynk08Vhal.ELECTRIC_RANGE, 4, 389, true);
        assertFalse(cache.reading(Lynk08Vhal.Signal.RANGE).known());
        cache.update(Lynk08Vhal.ELECTRIC_RANGE, 0, 137, true);
        cache.update(Lynk08Vhal.CAPACITY_WH, 0, 44100, true);
        assertEquals(137, cache.reading(Lynk08Vhal.Signal.RANGE).v, 0);
        assertEquals(44100, cache.reading(Lynk08Vhal.Signal.CAPACITY).v, 0);
        cache.update(Lynk08Vhal.ELECTRIC_RANGE, 0, Double.NaN, true);
        assertFalse(cache.reading(Lynk08Vhal.Signal.RANGE).known());
        cache.update(Lynk08Vhal.CHARGE_STATE, 0, 15, true);
        assertFalse(cache.reading(Lynk08Vhal.Signal.CHARGING).known());
        cache.update(Lynk08Vhal.CHARGE_STATE, 0, 15, false);
        assertEquals(15, cache.reading(Lynk08Vhal.Signal.CHARGING).v, 0);

        // Multi-area trip computer (area=1 only) and 4-wheel TPMS (areas 1/2/4/8) validate exact area IDs.
        cache.update(Lynk08Vhal.TRIP_AVG_ELC_ID, 0, 99.0, true);
        cache.update(Lynk08Vhal.TRIP_AVG_ELC_ID, 2, 0.0, true);
        assertFalse(cache.reading(Lynk08Vhal.Signal.TRIP_AVG_ELC).known());
        cache.update(Lynk08Vhal.TRIP_AVG_ELC_ID, 1, 17.8, true);
        assertEquals(17.8, cache.reading(Lynk08Vhal.Signal.TRIP_AVG_ELC).v, 0.001);
        cache.update(Lynk08Vhal.TIRE_PRESSURE_ID, 1, 2.6, true);
        cache.update(Lynk08Vhal.TIRE_PRESSURE_ID, 2, 2.5, true);
        assertEquals(2.6, cache.reading(Lynk08Vhal.Signal.TIRE_PRESSURE_FL).v, 0.001);
        assertEquals(2.5, cache.reading(Lynk08Vhal.Signal.TIRE_PRESSURE_FR).v, 0.001);
        assertFalse(cache.reading(Lynk08Vhal.Signal.TIRE_PRESSURE_RL).known());

        assertEquals("Standard", Lynk08Vhal.driveModeLabel(16));
        assertEquals("Force charge", Lynk08Vhal.hybridBatteryModeLabel(3));
        assertEquals("Low", Lynk08Vhal.regenLevelLabel(1));
        assertEquals("Normal", Lynk08Vhal.batteryWarningLabel(1));
        assertEquals("Normal", Lynk08Vhal.thermalRunawayLabel(0));

        cache.disconnect();
        assertFalse(cache.available());
    }

    @Test public void chargerStatesDoNotInferChargingFromAConnectorOrFault() {
        assertEquals("dc", VehicleBatteryReader.lynk08ChargingKind(15d, 21d, null, null));
        assertEquals("", VehicleBatteryReader.lynk08ChargingKind(0d, 10d, null, null));
        assertNull(VehicleBatteryReader.lynk08ChargingKind(null, 21d, null, null));
        assertNull(VehicleBatteryReader.lynk08ChargingKind(null, null, 3d, 3d));
        assertNull(VehicleBatteryReader.lynk08ChargingKind(null, null, 13d, 8d));
        assertEquals("ac", VehicleBatteryReader.lynk08ChargingKind(null, null, 0d, 2d));
        assertEquals("dc", VehicleBatteryReader.lynk08ChargingKind(null, null, 12d, null));
    }
}
