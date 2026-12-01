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
        l.sample(s(t += 10_000, P, 0, 136, 0.3, 21_000, 49, false));
        List<EnergyModel.Trip> trips = l.trips();
        assertEquals(1, trips.size());
        EnergyModel.Trip trip = trips.get(0);
        assertEquals(36, trip.km(), 0);
        assertEquals(5_000, trip.usedWh, 30);
        assertEquals(0, trip.regenWh, 0);
        assertEquals(1, l.parks().size()); // the 10 s park before it is too short to keep; the one after is open
        assertTrue(new File(dir, "trips.csv").isFile());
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
        assertEquals(400, p.offlineWh, 0);
        assertEquals(8 * 3_600_000L, p.parkedMs, 1);
        assertTrue(!p.estimated);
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

    @Test public void theRealRangeUsesTheLast200km() {
        EnergyModel.Trip old = new EnergyModel.Trip(0, 1, 0, 300, 60_000, 0, 0, 0, N, N, N, N);   // 20 kWh/100km
        EnergyModel.Trip last = new EnergyModel.Trip(2, 3, 300, 500, 26_000, 0, 0, 0, N, N, N, N); // 13 kWh/100km
        EnergyModel.Recent r = EnergyModel.recent(java.util.Arrays.asList(old, last));
        assertEquals(130, r.whPerKm, 0.01);
        assertEquals(200, r.km, 0);
        assertTrue(r.enough());
        assertTrue(!EnergyModel.recent(java.util.Collections.singletonList(
                new EnergyModel.Trip(0, 1, 0, 30, 4_000, 0, 0, 0, N, N, N, N))).enough());
    }
}
