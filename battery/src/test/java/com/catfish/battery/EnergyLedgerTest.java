package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class EnergyLedgerTest {
    private File dir;
    private static final double P = CarSignals.GEAR_PARK, D = 8, N = Double.NaN;

    @Before public void setUp() throws Exception { dir = Files.createTempDirectory("ledger").toFile(); VehicleProfile.reset(); }

    @After public void tearDown() {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) f.delete();
        dir.delete();
        VehicleProfile.reset();
    }

    private static EnergyLedger.Sample s(long ts, double gear, double kmh, double odo, double kw, double left, double soc, boolean charging) {
        return new EnergyLedger.Sample(ts, gear, kmh, odo, kw, 500, 100, left, soc, charging);
    }

    @Test public void aDriveBetweenTwoParksIsOneTripWithItsEnergy() {
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        l.sample(s(t, P, 0, 100, 0.3, 26_000, 60, false));
        l.sample(s(t += 10_000, P, 0, 100, 0.3, 26_000, 60, false));
        // 30 min at 10 kW out, 36 km: 5 kWh, 13.9 kWh/100km
        for (int i = 1; i <= 180; i++) l.sample(s(t += 10_000, D, 72, 100 + Math.floor(i * 0.2), 10, 26_000 - i * 28, 60 - i * 0.06, false));
        // parked: the trip ends once the stop has lasted STOP_MS (3 min)
        for (int i = 0; i <= 18; i++) l.sample(s(t += 10_000, P, 0, 136, 0.3, 21_000, 49, false));
        List<EnergyModel.Trip> trips = l.trips();
        assertEquals(1, trips.size());
        EnergyModel.Trip trip = trips.get(0);
        assertEquals(36, trip.km(), 0);
        assertEquals(5_000, trip.usedWh, 30);
        assertEquals(0, trip.regenWh, 0);
        assertEquals(1, l.parks().size()); // the 10 s park before it is too short to keep; the one after is open
        assertTrue(new File(dir, "trips.csv").isFile());
    }

    /** Owner, 2026-12-01: 1.9.0 cut a 26 min drive into 9 trips, one per red light. */
    @Test public void aStopAtTheLightsStaysInTheTrip() {
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        for (int i = 1; i <= 30; i++) l.sample(s(t += 10_000, D, 40, 100 + i / 10, 8, N, N, false)); // 5 min, 3 km
        // 80 s standing, even reading Park (the dead GEAR_SELECTION did): 1 kW of climate
        for (int i = 0; i < 8; i++) l.sample(s(t += 10_000, P, 0, 103, 1, N, N, false));
        for (int i = 1; i <= 30; i++) l.sample(s(t += 10_000, D, 40, 103 + i / 10, 8, N, N, false));
        assertEquals(1, l.trips().size());
        assertTrue(l.parks().isEmpty());
        EnergyModel.Trip trip = l.trips().get(0);
        assertEquals(6, trip.km(), 0);
        // 59 driving steps at 8 kW plus the 8 standing steps at 1 kW, all in the trip
        assertEquals(59 * 8 * 10 / 3.6 + 8 * 10 / 3.6, trip.usedWh, 1);
    }

    @Test public void aLongStopEndsTheTripWhereTheStopBegan() {
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        for (int i = 1; i <= 12; i++) l.sample(s(t += 10_000, D, 60, 100 + i / 6, 10, N, 60, false));
        long lastMoving = t;
        long stopped = t + 10_000;
        for (int i = 1; i <= 18; i++) l.sample(s(t += 10_000, P, 0, 102, 0.5, N, 59, false)); // 170 s: still a stop
        assertTrue(l.parks().isEmpty());
        l.sample(s(t += 10_000, P, 0, 102, 0.5, N, 59, false)); // 180 s: the trip ends where the stop began
        assertEquals(1, l.trips().size());
        assertEquals(lastMoving, l.trips().get(0).end);
        assertEquals(1, l.parks().size());
        assertEquals(stopped, l.parks().get(0).start);
        assertEquals(19 * 10 * 0.5 / 3.6, l.parks().get(0).onlineWh, 0.5); // the stop's energy went to the park
        l.sample(s(t += 10_000, D, 30, 103, 10, N, 59, false));
        assertEquals(2, l.trips().size()); // moving off after it is a new trip
    }

    @Test public void tripsCutByShortStopsAreJoinedWhenLoaded() throws Exception {
        // the car's 18:20-18:46 drive as 1.9.0 wrote it (shortened): fragments with 20-60 s parks between them
        Files.write(new File(dir, "trips.csv").toPath(), (EnergyLedger.TRIP_HEADER + "\n"
                + "1000000,1110000,49319,49320,270,10,5,0,,,94.35,93.8,,\n"
                + "1170000,1260000,49320,49321,128,5,5,0,,,93.65,93.2,,\n"
                + "1290000,1690000,49321,49326,996,40,20,0,,,93.3,91.85,,\n"
                + "4690000,4900000,49326,49328,300,10,5,0,,,90,89,,\n").getBytes());
        Files.write(new File(dir, "parks.csv").toPath(), (EnergyLedger.PARK_HEADER + "\n"
                + "1120000,1170000,50000,14,0,0,93.8,93.65\n"
                + "1270000,1290000,20000,6,0,0,93.2,93.3\n"
                + "1700000,4690000,2990000,150,0,0,91.85,90\n").getBytes());
        EnergyLedger l = new EnergyLedger(dir);
        List<EnergyModel.Trip> trips = l.trips();
        assertEquals(2, trips.size()); // the first three are one drive; the one after a 50 min park stays apart
        EnergyModel.Trip drive = trips.get(0);
        assertEquals(1000000, drive.start);
        assertEquals(1690000, drive.end);
        assertEquals(7, drive.km(), 0);
        assertEquals(270 + 128 + 996 + 14 + 6, drive.usedWh, 0); // the stops' energy is part of the drive
        assertEquals(94.35, drive.socStart, 0);
        assertEquals(1, l.parks().size());
        assertEquals(2990000, l.parks().get(0).parkedMs);
        // the files keep what was written
        assertEquals(5, Files.readAllLines(new File(dir, "trips.csv").toPath()).size());
    }

    @Test public void dx11RecordsAvailableOdometerEndpointsAndEnergyThroughRestart() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        EnergyLedger ledger = new EnergyLedger(dir);
        long t = 1_000_000;
        ledger.sample(s(t, D, 35, 12345.9, 10, N, 80, false));
        ledger.sample(s(t + 10_000, D, 35, 12346.1, 10, N, 79.9, false).withEnergy(28, 0));
        ledger.saveOpen();
        EnergyModel.Trip restored = new EnergyLedger(dir).trips().get(0);
        assertEquals(0.2, restored.km(), 1e-9);
        assertEquals(28, restored.usedWh, 0.5);
    }

    @Test public void dx11TracksWholeKmFallbackTripsAndParkDrain() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        EnergyLedger ledger = new EnergyLedger(dir);
        long t = 1_000_000;
        ledger.sample(s(t, D, 50, 73247, 15, N, 72.8, false));
        for (int i = 1; i <= 12; i++) {
            ledger.sample(s(t + i * 10_000L, D, 50, 73247 + (i >= 6 ? 1 : 0), 15, N, 72.8 - i * 0.1, false).withEnergy(42, 0));
        }
        ledger.sample(s(t + 130_000L, P, 0, 73248, 0.35, N, 71.6, false));
        ledger.sample(s(t + 400_000L, P, 0, 73248, 0.35, N, 71.6, false));
        assertEquals(1, ledger.trips().size());
        assertEquals(1.0, ledger.trips().get(0).km(), 1e-9);
        assertTrue(ledger.trips().get(0).usedWh > 400);
        assertEquals(1, ledger.parks().size());
        assertTrue(Double.isFinite(ledger.parks().get(0).wh()));
    }

    @Test public void dx11CanContinueAnOldAppsOpenTripWithAMatchingCheckpoint() throws Exception {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        long end = 1_070_000L;
        EnergyModel.Trip old = new EnergyModel.Trip(1_000_000L, end, 100.1, 101.0, N, N, 0, 0, N, N, 85, 84);
        Files.write(new File(dir, "energy-open.csv").toPath(),
                ("last," + end + ",,84\ntrip," + old.csv() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        EnergyLedger ledger = new EnergyLedger(dir);
        ledger.sample(s(end + 180_000L, D, 40, 102.1, N, N, 83, false));
        assertEquals(1, ledger.trips().size());
        assertEquals(2.0, ledger.trips().get(0).km(), 1e-9);
    }

    @Test public void aTripKeepsTheRatedRemainingRangeAtItsEnds() {
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        l.sample(new EnergyLedger.Sample(t, D, 60, 100, 10, 500, 100, N, 60, N, false)); // not reported yet
        for (int i = 1; i <= 20; i++) l.sample(new EnergyLedger.Sample(t += 10_000, D, 60, 100 + i, 10, 500, 100, N, 60, 269 - i, false));
        l.sample(s(t += 10_000, P, 0, 120, 0.3, N, 58, false));
        EnergyModel.Trip trip = l.trips().get(0);
        assertEquals(268, trip.ratedStart, 0); // the first reading, once the car gives one
        assertEquals(249, trip.ratedEnd, 0);
    }

    @Test public void regenAndChargingAreKeptApart() {
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        l.sample(s(t, D, 50, 10, 20, N, N, false));
        l.sample(s(t += 10_000, D, 50, 12, -36, N, N, false)); // 100 Wh back in
        l.sample(s(t += 10_000, P, 0, 12, 0, N, N, false));
        assertEquals(100, l.trips().get(0).regenWh, 0.5);
        l.sample(s(t += 10_000, P, 0, 11, -7, N, N, true)); // charging: counted nowhere, and it ends the park
        l.sample(s(t += 10_000, P, 0, 11, -7, N, N, true));
        assertTrue(l.parks().isEmpty()); // the 10 s park before the charge is too short to keep
        l.sample(s(t += 10_000, P, 0, 11, 0.2, N, N, false)); // after the charge: a new park
        assertEquals(1, l.parks().size());
        assertEquals(0, l.parks().get(0).onlineWh, 1); // none of the charge power
    }

    @Test public void theHeadUnitOffTimeIsParkedWithTheBmsDrop() {
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        l.sample(s(t, P, 0, 10, 0.2, 26_220, 60.85, false));
        l.sample(s(t += 8 * 3_600_000L, P, 0, 10, 0.2, 25_820, 59.9, false)); // overnight: 400 Wh gone
        EnergyModel.Park p = l.parks().get(0);
        // no energy per SOC point measured yet: the BMS's available energy, which the cooling pack also moves: marked
        assertEquals(400, p.offlineWh, 0);
        assertEquals(8 * 3_600_000L, p.parkedMs, 1);
        assertTrue(p.estimated);
    }

    @Test public void theHeadUnitOffTimeIsTheSocDropOnceTheEnergyPerPointIsKnown() {
        VehicleProfile.setMeasuredWhPerSoc(390);
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        l.sample(s(t, P, 0, 10, 0.2, 26_220, 60.85, false));
        // overnight in the cold: the available energy fell 600 Wh, the SOC 0.95 points
        l.sample(s(t += 8 * 3_600_000L, P, 0, 10, 0.2, 25_620, 59.9, false));
        EnergyModel.Park p = l.parks().get(0);
        assertEquals(0.95 * 390, p.offlineWh, 0.01);
        assertTrue(!p.estimated);
    }

    @Test public void dataLostMidDriveDoesNotEndTheTrip() {
        VehicleProfile.setMeasuredWhPerSoc(400);
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        for (int i = 1; i <= 12; i++) l.sample(s(t += 10_000, D, 50, 100 + i * 0.14, 10, N, 80 - i * 0.03, false));
        // 3 min without data (an app restart) while the car went on about 2.5 km and half a SOC point
        t += 180_000;
        for (int i = 1; i <= 12; i++) l.sample(s(t += 10_000, D, 50, 104.2 + i * 0.14, 10, N, 79.14 - i * 0.03, false));
        assertEquals(1, l.trips().size());
        assertTrue(l.parks().isEmpty());
        EnergyModel.Trip trip = l.trips().get(0);
        assertEquals(105.88 - 100.14, trip.km(), 1e-6);
        // 11 + 11 steps at 10 kW (the first sample after the gap has no step), plus the gap: (79.64 - 79.11) x 400 Wh
        assertEquals(22 * 10 * 10 / 3.6 + 0.53 * 400, trip.usedWh, 0.5);
    }

    @Test public void aRestartMidDriveBridgesOnlyPlausibleTravelFromTheLastSample() {
        EnergyLedger ledger = new EnergyLedger(dir);
        long t = 1_000_000L;
        ledger.sample(s(t, D, 45, 100, 8, N, 80, false));
        ledger.sample(s(t + 10_000, D, 45, 101.2, 8, N, 79, false));
        ledger.saveOpen();
        ledger = new EnergyLedger(dir);
        ledger.sample(s(t + 190_000, D, 45, 103.1, 8, N, 78, false));
        assertEquals(1, ledger.trips().size());
        assertEquals(3.1, ledger.trips().get(0).km(), 1e-9);

        // A counter discontinuity is neither a continuation nor hours of parked consumption.
        ledger.sample(s(t + 370_000, D, 45, 900, 8, N, 75, false));
        assertEquals(2, ledger.trips().size());
        assertTrue(ledger.parks().isEmpty());
    }

    @Test public void travelBetweenParkedEndpointsIsNotParkedEnergyOrTime() {
        EnergyLedger ledger = new EnergyLedger(dir);
        long t = 1_000_000L;
        ledger.sample(s(t, P, 0, 100.0, 0, 20_000, 60, false));
        ledger.sample(s(t + 3_600_000L, P, 0, 110.3, 0, 18_000, 55, false));
        for (EnergyModel.Park park : ledger.parks()) {
            assertEquals(0, park.offlineWh, 0);
            assertEquals(0, park.parkedMs);
        }
    }

    @Test public void dx11MissingCounterCannotBridgeUsingAnOlderSample() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        EnergyLedger ledger = new EnergyLedger(dir);
        long t = 1_000_000L;
        ledger.sample(s(t, D, 40, 12345.9, 8, N, 80, false));
        for (int i = 1; i <= 6; i++)
            ledger.sample(s(t + i * 10_000L, D, 40, N, 8, N, 79, false).withEnergy(30, 7));
        ledger.sample(s(t + 240_000L, D, 40, 12346.9, 8, N, 78, false));
        assertEquals(2, ledger.trips().size());
        assertEquals(180, ledger.trips().get(0).usedWh, 0.5);
        assertEquals(42, ledger.trips().get(0).regenWh, 0.5);
        assertTrue(ledger.parks().isEmpty());
    }

    /** E245 asleep overnight: the 0.1 km CAN odometer before the sleep, the floored 1 km VHAL value at the wake. */
    @Test public void aParkKeepsItsDrainAcrossTheOdometerResolutionSwitch() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        VehicleProfile.observeUsableEnergy(43_200);
        EnergyLedger l = new EnergyLedger(dir);
        l.sample(s(1_000_000L, P, 0, 12345.6, 0, N, 61, false));
        assertTrue(l.mayBeParkedGap(P, 0, 12345));
        l.sample(s(4_600_000L, P, 0, 12345, 0, N, 60, false));
        assertEquals(1, l.parks().size());
        assertEquals(432, l.parks().get(0).offlineWh, 0.5);
        // a kilometre or more is a drive the app did not see, not parking
        assertTrue(!l.mayBeParkedGap(P, 0, 12346.1));
    }

    @Test public void withoutTheBmsTheOfflineDropComesFromTheSoc() {
        VehicleProfile.observeUsableEnergy(43_200);
        EnergyLedger l = new EnergyLedger(dir);
        l.sample(s(1_000_000L, P, 0, 10, 0, N, 61, false));
        l.sample(s(4_600_000L, P, 0, 10, 0, N, 60, false));
        EnergyModel.Park p = l.parks().get(0);
        assertEquals(432, p.offlineWh, 0.5);
        assertTrue(p.estimated);
    }

    @Test public void aChargeWhileOffIsNotParking() {
        EnergyLedger l = new EnergyLedger(dir);
        l.sample(s(1_000_000L, P, 0, 10, 0, 20_000, 46, false));
        l.sample(s(4_600_000L, P, 0, 10, 0, 30_000, 70, false));
        for (EnergyModel.Park p : l.parks()) assertEquals(0, p.offlineWh, 0);
    }

    @Test public void openTripsSurviveARestart() {
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000;
        for (int i = 0; i < 8; i++) l.sample(s(t += 10_000, D, 60, 10 + i, 12, N, N, false));
        l.saveOpen();
        EnergyLedger again = new EnergyLedger(dir);
        assertEquals(1, again.trips().size());
        assertEquals(7, again.trips().get(0).km(), 0);
    }

    @Test public void theRealRangeUsesTheLast100kmOfTheLast30Days() {
        long day = 86_400_000L, now = 100 * day;
        EnergyModel.Trip old = new EnergyModel.Trip(now - 3 * day, now - 3 * day + 1, 0, 300, 60_000, 0, 0, 0, N, N, N, N); // 20
        EnergyModel.Trip last = new EnergyModel.Trip(now - day, now - day + 1, 300, 400, 13_000, 0, 0, 0, N, N, N, N);       // 13
        EnergyModel.Recent r = EnergyModel.recent(java.util.Arrays.asList(old, last), now);
        assertEquals(130, r.whPerKm, 0.01); // the newest 100 km are enough
        assertEquals(100, r.km, 0);
        assertTrue(r.enough());
        // a drive older than 30 days does not count, however little was driven since
        EnergyModel.Trip months = new EnergyModel.Trip(now - 60 * day, now - 60 * day + 1, 0, 300, 30_000, 0, 0, 0, N, N, N, N);
        EnergyModel.Trip shortRecent = new EnergyModel.Trip(now - day, now - day + 1, 300, 320, 3_000, 0, 0, 0, N, N, N, N);
        EnergyModel.Recent few = EnergyModel.recent(java.util.Arrays.asList(months, shortRecent), now);
        assertEquals(20, few.km, 0);
        assertTrue(!few.enough()); // under 30 km
    }
}
