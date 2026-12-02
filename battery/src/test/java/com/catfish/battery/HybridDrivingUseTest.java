package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Plug-in hybrid (DX11): driving use and the real range rest on electric km only (1.9.4). */
public class HybridDrivingUseTest {
    private static final double P = CarSignals.GEAR_PARK, D = 8, N = Double.NaN;
    private File dir;

    @Before public void setUp() throws Exception { dir = Files.createTempDirectory("hybrid").toFile(); VehicleProfile.reset(); }

    @After public void tearDown() {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) f.delete();
        dir.delete();
        VehicleProfile.reset();
    }

    @Test public void theIntegratorKeepsTheEnginesShareApart() {
        PowerIntegrator p = new PowerIntegrator();
        long t = 0;
        // 60 s on electricity at 10 kW and 36 km/h, then 60 s with the engine running and the pack taking 5 kW
        for (int i = 0; i <= 60; i++) p.add(t += 1000, 10d, 36d, false);
        for (int i = 0; i < 60; i++) p.add(t += 1000, -5d, 36d, true);
        double[] all = p.totals(), eng = p.engineTotals();
        assertEquals(10 * 60 / 3.6 + 2.5 / 3.6, all[0], 0.01);       // out: the electric minute and half the switch-over second
        assertEquals(5 * 59 / 3.6, all[1], 0.01);                    // in: the rest of the engine minute
        assertEquals(2.5 / 3.6, eng[0], 0.01);                       // the switch-over second counts as engine
        assertEquals(all[1], eng[1], 1e-9);
        assertEquals(1.2, eng[2], 0.001);                            // 120 s at 36 km/h
        assertEquals(0.6, eng[3], 0.001);                            // 60 s of it with the engine
        // the one-argument form stays electric, with no distance
        PowerIntegrator plain = new PowerIntegrator();
        plain.add(0, 10d);
        plain.add(1000, 10d);
        assertEquals(0, plain.engineTotals()[0], 0);
        assertEquals(0, plain.engineTotals()[2], 0);
    }

    @Test public void consumptionAndTheRealRangeLeaveTheEngineKmOut() {
        // 20 km: 12 on electricity using 2.4 kWh (20 kWh/100km), 8 with the engine charging the pack 1 kWh
        EnergyModel.Trip mixed = new EnergyModel.Trip(0, 3_600_000L, 100, 120, 2400, 1000, 0, 0, N, N, 80, 78, N, N, 8, -1000);
        assertEquals(12, mixed.evKm(), 1e-9);
        assertEquals(2400, mixed.evNetWh(), 1e-9);
        assertTrue(mixed.engineRan());
        assertTrue(Double.isNaN(mixed.achievement(400)));          // its SOC drop does not measure electric km
        EnergyModel.Summary s = EnergyModel.summarize(Arrays.asList(mixed), Arrays.asList(), 0, 3_600_000L);
        assertEquals(20, s.km, 1e-9);
        assertEquals(12, s.evKm, 1e-9);
        assertEquals(8, s.engineKm(), 1e-9);
        assertEquals(20, s.driveKwh100(), 1e-9);                   // not 1400 Wh / 20 km = 7
        EnergyModel.Recent r = EnergyModel.recent(Arrays.asList(mixed), 3_600_000L);
        assertEquals(200, r.whPerKm, 1e-9);
        assertEquals(12, r.km, 1e-9);
        // the energy per SOC point stays at the pack: all of a trip's net energy over its SOC drop, engine or not
        EnergyModel.Trip longer = new EnergyModel.Trip(0, 3_600_000L, 100, 140, 4800, 2000, 0, 0, N, N, 80, 74, N, N, 16, -2000);
        assertEquals(2800 / 6.0, EnergyModel.whPerSoc(Arrays.asList(longer)), 1e-9);
    }

    @Test public void tripRowsKeepTheEngineSplitAndOldRowsReadAsElectric() {
        EnergyModel.Trip t = new EnergyModel.Trip(1, 2, 100.3, 112.5, 3000, 400, 0, 0, N, N, 70, 66, N, N, 4.25, 650);
        EnergyModel.Trip back = EnergyModel.Trip.parse(t.csv());
        assertEquals(4.25, back.engineKm, 1e-9);
        assertEquals(650, back.engineNetWh, 1e-9);
        assertEquals(16, EnergyLedger.TRIP_HEADER.split(",").length);
        assertEquals(16, t.csv().split(",", -1).length);
        // a 1.9.3 row (14 columns) and an electric row (empty engine columns)
        EnergyModel.Trip old = EnergyModel.Trip.parse("1,2,100,112,3000,400,0,0,,,70,66,300,250");
        assertEquals(0, old.engineKm, 0);
        assertEquals(12, old.evKm(), 1e-9);
        EnergyModel.Trip ev = EnergyModel.Trip.parse(new EnergyModel.Trip(1, 2, 100, 112, 3000, 400, 0, 0, N, N, 70, 66).csv());
        assertEquals(0, ev.engineKm, 0);
        assertEquals(0, ev.engineNetWh, 0);
        // joined fragments add their engine parts
        List<EnergyModel.Trip> joined = EnergyModel.mergeShortStops(Arrays.asList(t,
                new EnergyModel.Trip(60_000, 120_000, 112.5, 115, 500, 0, 0, 0, N, N, 66, 65, N, N, 1, 100)), Arrays.asList(), 180_000L).trips;
        assertEquals(1, joined.size());
        assertEquals(5.25, joined.get(0).engineKm, 1e-9);
        assertEquals(750, joined.get(0).engineNetWh, 1e-9);
    }

    @Test public void theRangeCardAndHeroLeaveOutWhatTheCarDoesNotGive() throws Exception {
        String json = "{\"streamConnected\":true,\"rangeKm\":161,\"flow\":{\"rangeMode\":1},\"cells\":[]}";
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        SchematicData dx11 = new SchematicData(new org.json.JSONObject(json));
        assertTrue(dx11.rangeShown[SchematicData.RANGE_RATED_VIEW]);
        assertTrue(!dx11.rangeShown[SchematicData.RANGE_DYNAMIC_VIEW]); // not given while the car shows rated
        assertTrue(dx11.rangeShown[SchematicData.RANGE_REAL_VIEW]);     // collecting: it comes with the km
        assertTrue(!dx11.showSoh);
        assertTrue(!dx11.showLvSoc);
        assertTrue(!VehicleProfile.showsCellsView());
        assertTrue(!VehicleProfile.showsHealthPage());
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        SchematicData e5 = new SchematicData(new org.json.JSONObject(json));
        assertTrue(e5.rangeShown[SchematicData.RANGE_DYNAMIC_VIEW]);
        assertTrue(e5.showSoh);
        assertTrue(e5.showLvSoc);
        assertTrue(VehicleProfile.showsCellsView());
        assertTrue(VehicleProfile.showsHealthPage());
    }

    private static EnergyLedger.Sample s(long ts, double gear, double kmh, double odo, double soc) {
        return new EnergyLedger.Sample(ts, gear, kmh, odo, 0, 0, 0, N, soc, false);
    }

    @Test public void theLedgerSplitsADriveByTheEngine() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        EnergyLedger l = new EnergyLedger(dir);
        long t = 1_000_000L;
        l.sample(s(t, P, 0, 200, 70));
        // 3 min on electricity, 1 min with the engine (the integrator's split), 30 s standing in D while it charges
        for (int i = 1; i <= 18; i++) l.sample(s(t += 10_000, D, 60, 200 + i / 6.0, 70 - i * 0.05).withEnergy(40, 0).withEngine(0, 0));
        for (int i = 1; i <= 6; i++) l.sample(s(t += 10_000, D, 60, 203 + i / 6.0, 69.1).withEnergy(0, 15).withEngine(-15, 1 / 6.0));
        for (int i = 1; i <= 3; i++) l.sample(s(t += 10_000, D, 0, 204, 69.1).withEnergy(0, 10).withEngine(-10, 0));
        for (int i = 1; i <= 3; i++) l.sample(s(t += 10_000, D, 60, 204 + i / 6.0, 69).withEnergy(40, 0).withEngine(0, 0));
        EnergyModel.Trip trip = l.trips().get(0);
        assertEquals(204.5 - (200 + 1 / 6.0), trip.km(), 1e-9);
        assertEquals(1.0, trip.engineKm, 1e-9);
        assertEquals(-120, trip.engineNetWh, 1e-9);                // standing in D with the engine counts too
        assertEquals(trip.km() - 1.0, trip.evKm(), 1e-9);
        assertEquals(21 * 40, trip.evNetWh(), 1e-9);
        // without the one-second split a hybrid's step counts as engine (unknown is not electric)
        EnergyLedger.Sample unsplit = s(0, D, 36, 0, 50).withEnergy(10, 0);
        assertEquals(10, unsplit.engine(10_000, unsplit.energy(10_000))[0], 1e-9);
        assertEquals(0.1, unsplit.engine(10_000, unsplit.energy(10_000))[1], 1e-9);
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertEquals(0, unsplit.engine(10_000, unsplit.energy(10_000))[1], 0);
    }
}
