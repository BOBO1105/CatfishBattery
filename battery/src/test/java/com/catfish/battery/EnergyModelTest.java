package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class EnergyModelTest {
    private static final double N = Double.NaN;
    private static final long H = 3_600_000L;

    @Test public void canTenthsRoundTripThroughTripHistory() {
        EnergyModel.Trip trip = new EnergyModel.Trip(1L, 2L, 12345.9, 12346.1, 0, 0, 0, 0,
                Double.NaN, Double.NaN, 80, 79);
        EnergyModel.Trip restored = EnergyModel.Trip.parse(trip.csv());
        assertEquals(12345.9, restored.odoStart, 0);
        assertEquals(12346.1, restored.odoEnd, 0);
        assertEquals(0.2, restored.km(), 1e-9);
    }

    @Test public void aMissingCanEndpointDoesNotDiluteOtherTripsRangeAchievement() {
        EnergyModel.Trip known = new EnergyModel.Trip(0, H, 10, 25, 0, 0, 0, 0, N, N, 90, 85, 100, 85);
        EnergyModel.Trip missing = new EnergyModel.Trip(H, 2 * H, 25, N, 0, 0, 0, 0, N, N, 85, 80, 85, 70);
        EnergyModel.Summary summary = EnergyModel.summarize(Arrays.asList(known, missing), Collections.emptyList(), 0, 2 * H, 0);
        assertEquals(1d, summary.achievement(), 0);
    }

    @Test public void aTripAcrossTheEdgeCountsByItsShareOfTime() {
        assertEquals(0.5, EnergyModel.share(0, 10, 5, 100), 0);
        assertEquals(1, EnergyModel.share(5, 5, 0, 10), 0);
        assertEquals(0, EnergyModel.share(0, 10, 20, 30), 0);
        EnergyModel.Trip t = new EnergyModel.Trip(0, 2 * H, 0, 40, 6_000, 400, 600, 0, N, N, N, N);
        EnergyModel.Summary s = EnergyModel.summarize(Collections.singletonList(t), Collections.emptyList(), H, 10 * H);
        assertEquals(20, s.km, 0);
        assertEquals(14, s.driveKwh100(), 1e-9); // (6000 - 400) / 40 / 10
        assertEquals(400d / 6000, s.regenShare(), 1e-9);
    }

    @Test public void figuresWaitForEnoughData() {
        EnergyModel.Trip shortTrip = new EnergyModel.Trip(0, H, 0, 8, 1_200, 0, 0, 0, N, N, N, N);
        EnergyModel.Park shortPark = new EnergyModel.Park(H, 3 * H, 2 * H, 50, 0, false, 60, 59.8);
        EnergyModel.Summary s = EnergyModel.summarize(Collections.singletonList(shortTrip), Collections.singletonList(shortPark), 0, 4 * H);
        assertTrue(Double.isNaN(s.driveKwh100())); // 8 km < 10
        assertTrue(Double.isNaN(s.totalKwh100()));
        assertTrue(Double.isNaN(s.parkKwhDay()));  // 2 h < 6
    }

    @Test public void overallSpreadsParkingOverTheDistance() {
        EnergyModel.Trip t = new EnergyModel.Trip(0, H, 0, 50, 7_000, 500, 0, 0, N, N, N, N);
        EnergyModel.Park p = new EnergyModel.Park(H, 25 * H, 24 * H, 200, 400, true, 60, 58.6);
        EnergyModel.Summary s = EnergyModel.summarize(Collections.singletonList(t), Collections.singletonList(p), 0, 30 * H);
        assertEquals(13, s.driveKwh100(), 1e-9);
        assertEquals(14.2, s.totalKwh100(), 1e-9); // (6500 + 600) / 50 / 10
        assertEquals(0.6, s.parkKwhDay(), 1e-9);
        assertEquals(1.4, s.parkSocDay(), 1e-9);
        assertTrue(s.parkEstimated);
    }

    @Test public void rowsRoundTrip() {
        EnergyModel.Trip t = EnergyModel.Trip.parse(new EnergyModel.Trip(1, 2, 49313, 49349, 5000, 120, 300, 40, 26220, 21220, 60.85, 49.3).csv());
        assertEquals(36, t.km(), 0);
        assertEquals(4880, t.netWh(), 0);
        EnergyModel.Park p = EnergyModel.Park.parse(new EnergyModel.Park(1, 2, 3, 4, 5, true, N, 50).csv());
        assertTrue(p.estimated && Double.isNaN(p.socStart));
        assertEquals(null, EnergyModel.Trip.parse(EnergyLedger.TRIP_HEADER));
        EnergyModel.Trip rated = EnergyModel.Trip.parse(new EnergyModel.Trip(1, 2, 0, 36, 0, 0, 0, 0, N, N, 60, 50, 269, 229).csv());
        assertEquals(269, rated.ratedStart, 0);
        assertEquals(229, rated.ratedEnd, 0);
        // a row from before 1.8 (12 columns) still reads, without the rated remaining range
        EnergyModel.Trip old = EnergyModel.Trip.parse("1,2,49313,49349,5000,120,300,40,26220,21220,60.85,49.30");
        assertEquals(36, old.km(), 0);
        assertTrue(Double.isNaN(old.ratedStart) && Double.isNaN(old.ratedEnd));
    }

    @Test public void rangeAchievementIsKmOverTheRatedRangeUsed() {
        // the SOC drop x the car's rated km per SOC point first: 10 points x 4.4 km = 44 km for 36 km driven
        EnergyModel.Trip t = new EnergyModel.Trip(0, H, 0, 36, 5_000, 0, 0, 0, N, N, 60, 50, 269, 229);
        assertEquals(36d / 44, t.achievement(440), 1e-9);
        assertTrue(!t.ratedCoarse(440));
        // no fitted slope yet: the car's whole-km rated remaining range, 40 km, marked coarse
        assertEquals(0.9, t.achievement(0), 1e-9);
        assertTrue(t.ratedCoarse(0));
        // short trips get the fine drop: 3.4 km on 0.85 SOC points (3.74 km) is 91 %, under 10 km still not shown per trip
        EnergyModel.Trip shortOne = new EnergyModel.Trip(0, H, 100.0, 103.4, 500, 0, 0, 0, N, N, 60, 59.15, 269, 266);
        assertEquals(3.74, shortOne.ratedDrop(440), 1e-9);
        assertTrue(Double.isNaN(shortOne.achievement(440)));
        EnergyModel.Trip soc = new EnergyModel.Trip(H, 2 * H, 36, 69, 5_000, 0, 0, 0, N, N, 50, 40);
        assertEquals(33d / 44, soc.achievement(440), 1e-9);
        assertTrue(Double.isNaN(soc.achievement(0))); // no slope and no rated range: none
        // the window: (36 + 33) km / (44 + 44) km, both fine
        EnergyModel.Summary s = EnergyModel.summarize(Arrays.asList(t, soc), Collections.emptyList(), 0, 3 * H, 440);
        assertEquals(69d / 88, s.achievement(), 1e-9);
        assertTrue(!s.ratedCoarse);
        // without a slope only the trip with the car's rated range counts, coarse
        EnergyModel.Summary none = EnergyModel.summarize(Arrays.asList(t, soc), Collections.emptyList(), 0, 3 * H, 0);
        assertEquals(0.9, none.achievement(), 1e-9);
        assertTrue(none.ratedCoarse);
        assertTrue(Double.isNaN(EnergyModel.summarize(Collections.singletonList(soc), Collections.emptyList(), 0, 3 * H, 0).achievement()));
    }

    @Test public void theOdometerKeepsItsTenthAndEnergyPerSocPointComesFromDrives() {
        EnergyModel.Trip t = EnergyModel.Trip.parse(new EnergyModel.Trip(1, 2, 49316.9, 49320.3, 600, 100, 0, 0, N, N, 90, 89, N, N).csv());
        assertEquals(3.4, t.km(), 1e-9);
        // 2 trips: (1500 + 900) Wh net over (4 + 2) points = 400 Wh per point; under 5 points: none
        java.util.List<EnergyModel.Trip> trips = Arrays.asList(
                new EnergyModel.Trip(0, H, 0, 10, 1_700, 200, 0, 0, N, N, 94, 90),
                new EnergyModel.Trip(2 * H, 3 * H, 10, 16, 1_000, 100, 0, 0, N, N, 90, 88),
                new EnergyModel.Trip(4 * H, 5 * H, 16, 16.2, 30, 0, 0, 0, N, N, 88, 87.9)); // under half a point: left out
        assertEquals(400, EnergyModel.whPerSoc(trips), 1e-9);
        assertTrue(Double.isNaN(EnergyModel.whPerSoc(trips.subList(1, 3))));
    }

    @Test public void rangeViewsFollowTheCarAndTheMeasurement() {
        I18n.setZh(false);
        String[] v = new String[3], n = new String[3];
        // dynamic mode on the car (2026-12-01): 231 km shown, 269 km rated-condition, 26.2 kWh left, 13 kWh/100km over 100 km
        SchematicData.rangeViews(v, n, 2, 231, 269, 440, 26_220, 43_200, 130, 100);
        assertEquals("269", v[SchematicData.RANGE_RATED_VIEW]);
        assertEquals("231", v[SchematicData.RANGE_DYNAMIC_VIEW]);
        assertEquals("202", v[SchematicData.RANGE_REAL_VIEW]);
        assertEquals("", n[SchematicData.RANGE_RATED_VIEW]); // the car's own figures: the tab names them
        assertEquals("", n[SchematicData.RANGE_DYNAMIC_VIEW]);
        // rated mode: no dynamic figure; not enough driving: collecting
        SchematicData.rangeViews(v, n, 1, 267, N, 440, 26_220, 43_200, 130, 20);
        assertEquals("267", v[SchematicData.RANGE_RATED_VIEW]);
        assertEquals(UiFormat.MISSING, v[SchematicData.RANGE_DYNAMIC_VIEW]);
        assertEquals("Collecting", v[SchematicData.RANGE_REAL_VIEW]);
        assertEquals("Driven 20 / 30 km", n[SchematicData.RANGE_REAL_VIEW]); // 30 km of the last 30 days
        // no rated-condition signal: rated range x energy left / window
        SchematicData.rangeViews(v, n, 2, 231, N, 440, 26_220, 43_200, N, 0);
        assertEquals("≈ 267", v[SchematicData.RANGE_RATED_VIEW]);
    }

    @Test public void speedIsConvertedFromMetresPerSecond() {
        assertEquals(74.376, CarSignals.kmh(20.66), 1e-9);
        assertTrue(CarSignals.parked(CarSignals.GEAR_PARK));
        assertTrue(!CarSignals.parked(8));
        assertEquals(Arrays.asList("CAN 0x286 HvBattEgyAvlDcha1", "VHAL EV_BATTERY_LEVEL"),
                Arrays.asList(CarSignals.sources(CarSignals.Q.ENERGY_LEFT).get(0).name, CarSignals.sources(CarSignals.Q.ENERGY_LEFT).get(1).name));
    }
}
