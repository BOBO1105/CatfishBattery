package com.catfish.battery;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The gear check (owner's car, 2026-12-01): the Galaxy E5's GEAR_SELECTION is a dead 4 (Park, timestamp 0), so a Park
 * reading while the car moves is not believed and the next source (CURRENT_GEAR) is used.
 */
public class CarSignalsGearTest {
    private static final double P = CarSignals.GEAR_PARK, D = 8, R = 2;

    @Test public void parkWhileMovingIsNotBelieved() {
        assertFalse(CarSignals.plausibleGear(P, 78));
        assertFalse(CarSignals.plausibleGear(P, CarSignals.MOVING_KMH + 0.1));
    }

    @Test public void parkStandingStillAndEveryOtherGearAreKept() {
        assertTrue(CarSignals.plausibleGear(P, 0));
        assertTrue(CarSignals.plausibleGear(P, CarSignals.MOVING_KMH));
        assertTrue(CarSignals.plausibleGear(D, 0));   // waiting at the lights in D
        assertTrue(CarSignals.plausibleGear(D, 113));
        assertTrue(CarSignals.plausibleGear(R, 5));
    }

    @Test public void anUnknownSpeedDoesNotRuleParkOut() {
        assertTrue(CarSignals.plausibleGear(P, Double.NaN));
    }
}
