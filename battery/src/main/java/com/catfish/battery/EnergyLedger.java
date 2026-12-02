package com.catfish.battery;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits the pack's energy into driving, parking and charging, from the logger's 10 s samples (no extra polling).
 * Driving: gear not Park, or moving. A stop inside a drive (lights, traffic, a quick Park) stays in the trip, its energy
 * too, unless it lasts STOP_MS; then the trip ends where the stop began and the stop becomes the park (owner,
 * 2026-12-01: drives were cut at every red light). Parking: Park and not charging; while the head unit is off (a gap over GAP_MS),
 * the parked energy is the BMS's energy-left drop across the gap (CAN 0x286), else the SOC drop x the BMS window
 * (marked estimated). Charging is left out (the logger keeps charge sessions). Closed trips go to trips.csv, parks to
 * parks.csv; the open ones are saved to energy-open.csv once a minute so a restart carries them on.
 */
final class EnergyLedger {
    private static final String TAG = "CatfishEnergy";
    static final long GAP_MS = 60_000L, MAX_STEP_MS = 30_000L;
    static final String TRIP_HEADER = "start_ts,end_ts,odo_start,odo_end,used_wh,regen_wh,climate_wh,therm_wh,left_start_wh,left_end_wh,soc_start,soc_end,rated_start_km,rated_end_km,engine_km,engine_net_wh";
    static final String PARK_HEADER = "start_ts,end_ts,parked_ms,online_wh,offline_wh,estimated,soc_start,soc_end";
    /** A charge across a gap adds energy: more than this back in the pack means the gap was a charge, not parking. */
    static final double CHARGE_WH = 300;
    /** A SOC rise this large across a gap is a charge; an at-rest SOC correction stays below it. */
    static final double CHARGE_SOC = 1.0;
    /** A gap this short with the odometer moving on was data lost mid-drive (app restart), not a park. */
    static final long BRIDGE_MS = 30 * 60_000L;
    static final double BRIDGE_KM = 0.3;
    private static final int KEEP = 2000; // rows kept in memory (years of driving); the files keep everything
    private static final double MOVING_KMH = CarSignals.MOVING_KMH;
    /** A stop this long ends the trip; a shorter one is part of it. Also how close history fragments get joined. */
    static final long STOP_MS = 180_000L;

    /** One 10 s sample; NaN / null where the car did not say. */
    static final class Sample {
        final long ts;
        final double gear, speedKmh, odoKm, powerKw, cabinW, thermW, leftWh, soc, ratedKm;
        final boolean charging;

        Sample(long ts, double gear, double speedKmh, double odoKm, double powerKw, double cabinW, double thermW,
               double leftWh, double soc, boolean charging) {
            this(ts, gear, speedKmh, odoKm, powerKw, cabinW, thermW, leftWh, soc, Double.NaN, charging);
        }

        /** {@code ratedKm}: the car's rated-condition remaining range (DstEstimdToEmptyForDrvgElecPred). */
        Sample(long ts, double gear, double speedKmh, double odoKm, double powerKw, double cabinW, double thermW,
               double leftWh, double soc, double ratedKm, boolean charging) {
            this.ts = ts; this.gear = gear; this.speedKmh = speedKmh; this.odoKm = odoKm; this.powerKw = powerKw;
            this.cabinW = cabinW; this.thermW = thermW; this.leftWh = leftWh; this.soc = soc; this.ratedKm = ratedKm;
            this.charging = charging;
        }

        /** Pack energy out / in since the previous sample from the one-second integrator; NaN = use power x time. */
        double outWh = Double.NaN, inWh = Double.NaN;

        Sample withEnergy(double outWh, double inWh) {
            this.outWh = outWh;
            this.inWh = inWh;
            return this;
        }

        /** Plug-in hybrid: net pack Wh and km of the step while the engine ran or may have run; NaN = not split. */
        double engineNetWh = Double.NaN, engineKm = Double.NaN;

        Sample withEngine(double netWh, double km) {
            this.engineNetWh = netWh;
            this.engineKm = km;
            return this;
        }

        /**
         * {net Wh, km} of the step that the engine had a part in. Without the one-second split on a car with an engine
         * the whole step counts as engine (unknown is not electric); none on a car without one.
         */
        double[] engine(long stepMs, double[] energy) {
            if (!VehicleProfile.hasCombustionEngine()) return new double[] { 0, 0 };
            if (Double.isFinite(engineNetWh) && Double.isFinite(engineKm)) return new double[] { engineNetWh, engineKm };
            double km = Double.isFinite(speedKmh) && stepMs > 0 ? speedKmh * stepMs / 3_600_000d : 0;
            return new double[] { energy[0] - energy[1], km };
        }

        /** {out, in} Wh for the step: the integrator's when it covered it, else this sample's power over {@code stepMs}. */
        double[] energy(long stepMs) {
            if (!VehicleProfile.hasVerifiedCurrentDirection()) return new double[]{0, 0};
            if (Double.isFinite(outWh) && Double.isFinite(inWh)) return new double[] { outWh, inWh };
            if (!Double.isFinite(powerKw) || stepMs <= 0) return new double[] { 0, 0 };
            double wh = powerKw * stepMs / 3600d;
            return wh > 0 ? new double[] { wh, 0 } : new double[] { 0, -wh };
        }
    }

    /** An open trip or park, mutable while it runs. */
    private static final class OpenTrip {
        long start, end;
        double odoStart = Double.NaN, odoEnd = Double.NaN, used, regen, climate, therm, leftStart = Double.NaN,
                leftEnd = Double.NaN, socStart = Double.NaN, socEnd = Double.NaN, ratedStart = Double.NaN, ratedEnd = Double.NaN,
                engineKm, engineNet;

        EnergyModel.Trip frozen() {
            boolean direction = VehicleProfile.hasVerifiedCurrentDirection();
            return new EnergyModel.Trip(start, end, odoStart, odoEnd, direction ? used : Double.NaN, direction ? regen : Double.NaN, climate, therm, leftStart, leftEnd, socStart, socEnd,
                    ratedStart, ratedEnd, engineKm, direction ? engineNet : 0);
        }
    }

    private static final class OpenPark {
        long start, end, parkedMs;
        double online, offline, socStart = Double.NaN, socEnd = Double.NaN;
        boolean estimated;

        EnergyModel.Park frozen() {
            boolean direction = VehicleProfile.hasVerifiedCurrentDirection();
            return new EnergyModel.Park(start, end, parkedMs, direction ? online : Double.NaN,
                    direction ? offline : Double.NaN, estimated, socStart, socEnd);
        }
    }

    private static volatile EnergyModel.Recent recent = new EnergyModel.Recent(Double.NaN, 0);

    private final File dir;
    private final List<EnergyModel.Trip> trips = new ArrayList<>();
    private final List<EnergyModel.Park> parks = new ArrayList<>();
    private OpenTrip trip;
    private OpenPark park;
    /** A stop inside the open trip, not yet STOP_MS long: folded into the trip on moving off, else it becomes the park. */
    private OpenPark stop;
    private double stopRegen, stopClimate, stopTherm, stopEngineKm, stopEngineNet;
    private long lastTs;
    private double lastLeft = Double.NaN, lastSoc = Double.NaN, lastOdo = Double.NaN;
    private int sinceSave;

    EnergyLedger(File dir) {
        this.dir = dir;
        load();
        updateRecent();
        calibrate();
    }

    /** The energy per SOC point the drives show, for the SOC-based figures (VehicleProfile.whPerSocFlow). */
    private void calibrate() {
        if (!VehicleProfile.hasVerifiedCurrentDirection()) return;
        double wh = EnergyModel.whPerSoc(trips);
        if (Double.isFinite(wh)) VehicleProfile.setMeasuredWhPerSoc(wh);
    }

    /** Driving consumption over the last 100 km within 30 days (the real range), from closed and open trips. */
    static EnergyModel.Recent recent() { return recent; }

    File tripsFile() { return new File(dir, "trips.csv"); }
    File parksFile() { return new File(dir, "parks.csv"); }
    File openFile() { return new File(dir, "energy-open.csv"); }

    synchronized void sample(Sample s) {
        long dt = lastTs > 0 ? s.ts - lastTs : 0;
        if (dt > GAP_MS) { if (bridges(s, dt)) bridge(s); else gap(s); }
        boolean known = Double.isFinite(s.gear) || Double.isFinite(s.speedKmh);
        boolean driving = driving(s.gear, s.speedKmh);
        long step = dt > 0 && dt <= GAP_MS ? Math.min(dt, MAX_STEP_MS) : 0;
        if (s.charging) {
            // a charge ends the park: what follows is a new park from the charged SOC, not a "gain" while parked
            closeTrip();
            closePark(s.ts);
        } else if (!known) {
            // unknown gear counts nowhere
        } else if (driving) {
            closePark(s.ts);
            if (trip == null) {
                trip = new OpenTrip();
                trip.start = s.ts; trip.odoStart = s.odoKm; trip.leftStart = s.leftWh; trip.socStart = s.soc;
            } else if (stop != null) {
                foldStop(); // moving off within STOP_MS: the stop was part of the drive
            }
            double[] e = s.energy(step), eng = s.engine(step, e);
            trip.used += e[0];
            trip.regen += e[1];
            trip.engineNet += eng[0];
            trip.engineKm += eng[1];
            if (Double.isFinite(s.cabinW)) trip.climate += s.cabinW * step / 3_600_000d;
            if (Double.isFinite(s.thermW)) trip.therm += s.thermW * step / 3_600_000d;
            trip.end = s.ts;
            if (Double.isFinite(s.odoKm)) {
                trip.odoEnd = s.odoKm;
                if (!Double.isFinite(trip.odoStart)) trip.odoStart = s.odoKm;
            }
            if (Double.isFinite(s.leftWh)) trip.leftEnd = s.leftWh;
            if (Double.isFinite(s.soc)) trip.socEnd = s.soc;
            if (Double.isFinite(s.ratedKm)) { trip.ratedEnd = s.ratedKm; if (!Double.isFinite(trip.ratedStart)) trip.ratedStart = s.ratedKm; }
        } else if (trip != null) {
            // stopped inside a drive: held as a stop until it lasts STOP_MS
            if (stop == null) {
                stop = new OpenPark();
                stop.start = s.ts; stop.end = s.ts; stop.socStart = trip.socEnd; stop.socEnd = trip.socEnd;
                stopRegen = stopClimate = stopTherm = stopEngineKm = stopEngineNet = 0;
            }
            double[] e = s.energy(step), eng = s.engine(step, e);
            stop.online += e[0];
            stopRegen += e[1];
            stopEngineNet += eng[0];
            stopEngineKm += eng[1];
            if (Double.isFinite(s.cabinW)) stopClimate += s.cabinW * step / 3_600_000d;
            if (Double.isFinite(s.thermW)) stopTherm += s.thermW * step / 3_600_000d;
            stop.parkedMs += step;
            stop.end = s.ts;
            if (Double.isFinite(s.soc)) stop.socEnd = s.soc;
            if (stop.end - stop.start >= STOP_MS) closeTrip();
        } else {
            if (park == null) openPark(s.ts, s.soc);
            park.online += s.energy(step)[0];
            park.parkedMs += step;
            park.end = s.ts;
            if (Double.isFinite(s.soc)) park.socEnd = s.soc;
        }
        lastTs = s.ts;
        if (Double.isFinite(s.leftWh)) lastLeft = s.leftWh;
        if (Double.isFinite(s.soc)) lastSoc = s.soc;
        lastOdo = s.odoKm; // a missing counter must not bridge from an older sample (DX11)
        if (trip != null) updateRecent();
        if (++sinceSave >= 6) saveOpen();
    }

    /** The data stopped mid-drive and came back with the car further on: the trip goes on (a restart, a lost channel). */
    private boolean bridges(Sample s, long dt) {
        if (trip == null || s.charging || !driving(s.gear, s.speedKmh) || dt > BRIDGE_MS) return false;
        double km = s.odoKm - lastOdo;
        // Allow a whole-km counter step at either edge. A reset or a jump beyond road speed is not continuity.
        return km + 1e-9 >= BRIDGE_KM && km <= 1 + 300d * dt / 3_600_000d;
    }

    static final double SAME_PLACE_KM = 1.0;

    private static boolean driving(double gear, double speedKmh) {
        return Double.isFinite(gear) && !CarSignals.parked(gear) || speedKmh > MOVING_KMH;
    }

    /**
     * A moving endpoint or a counter that moved a kilometre or more rules out assigning the unobserved interval to
     * parking. Under 1 km is the same place: the odometer switches between the 0.1 km CAN value and the floored 1 km
     * VHAL value while the CAN frames are not forwarded (12345.6 before a sleep, 12345 at the wake), on E245 and DX11.
     */
    synchronized boolean mayBeParkedGap(double gear, double speedKmh, double odoKm) {
        if (driving(gear, speedKmh)) return false;
        if (Double.isFinite(lastOdo) && Double.isFinite(odoKm)) return Math.abs(odoKm - lastOdo) < SAME_PLACE_KM;
        return trip == null || stop != null;
    }

    /** The gap's energy joins the trip: the SOC drop x the energy per point (no power was read meanwhile). */
    private void bridge(Sample s) {
        if (stop != null) foldStop();
        if (!VehicleProfile.hasVerifiedCurrentDirection()) return;
        double per = VehicleProfile.whPerSocFlow();
        if (Double.isFinite(lastSoc) && Double.isFinite(s.soc) && per > 0) trip.used += Math.max(0, (lastSoc - s.soc) * per);
    }

    /**
     * The head unit was off between the last sample and this one: a park (or a charge, which is left out). The energy
     * gone is the SOC drop (coulomb counted) x the energy per point; the BMS's available energy, which falls as the
     * pack cools overnight and climbs as it warms, only when there is no SOC.
     */
    private void gap(Sample s) {
        boolean possiblyParked = mayBeParkedGap(s.gear, s.speedKmh, s.odoKm);
        closeTrip();
        if (!possiblyParked) {
            closePark(lastTs);
            return;
        }
        double before = lastLeft, after = s.leftWh, wh, per = VehicleProfile.whPerSocFlow();
        boolean estimated, socs = Double.isFinite(lastSoc) && Double.isFinite(s.soc);
        if (socs && per > 0) {
            wh = (lastSoc - s.soc) * per;
            estimated = !VehicleProfile.whPerSocMeasured();
        } else if (Double.isFinite(before) && Double.isFinite(after)) {
            wh = before - after;
            estimated = true;
        } else {
            wh = Double.NaN;
            estimated = true;
        }
        boolean charged = socs ? s.soc - lastSoc >= CHARGE_SOC : Double.isFinite(wh) && wh < -CHARGE_WH;
        if (charged) { closePark(lastTs); return; } // charged while off
        if (park == null) openPark(lastTs, lastSoc);
        park.parkedMs += s.ts - lastTs;
        park.end = s.ts;
        if (Double.isFinite(wh)) park.offline += Math.max(0, wh);
        park.estimated |= estimated || !Double.isFinite(wh);
    }

    private void openPark(long ts, double soc) {
        park = new OpenPark();
        park.start = ts; park.end = ts; park.socStart = soc; park.socEnd = soc;
    }

    /** The stop was part of the drive: its energy joins the trip, which goes on. */
    private void foldStop() {
        trip.used += stop.online;
        trip.regen += stopRegen;
        trip.climate += stopClimate;
        trip.therm += stopTherm;
        trip.engineNet += stopEngineNet;
        trip.engineKm += stopEngineKm;
        stop = null;
    }

    /** Ends the trip at its last moving sample; a stop held inside it becomes the open park. */
    private void closeTrip() {
        if (trip == null) return;
        EnergyModel.Trip t = trip.frozen();
        OpenPark held = stop;
        trip = null;
        stop = null;
        if (held != null) park = held;
        // a few seconds out of Park without moving (a manoeuvre) is not a trip
        if (t.end - t.start >= 60_000L || t.km() >= 1) {
            add(trips, t);
            append(tripsFile(), TRIP_HEADER, t.csv());
            updateRecent();
            calibrate();
        }
        saveOpen();
    }

    private void closePark(long ts) {
        if (park == null) return;
        if (ts > park.end) park.end = ts;
        EnergyModel.Park p = park.frozen();
        park = null;
        if (p.parkedMs < 60_000L && !(p.wh() >= 1)) return; // a stop at the lights in P
        add(parks, p);
        append(parksFile(), PARK_HEADER, p.csv());
        saveOpen();
    }

    private static <T> void add(List<T> list, T item) {
        list.add(item);
        if (list.size() > KEEP) list.remove(0);
    }

    private void updateRecent() {
        List<EnergyModel.Trip> all = new ArrayList<>(trips);
        if (trip != null) all.add(trip.frozen());
        recent = EnergyModel.recent(all, lastTs > 0 ? lastTs : System.currentTimeMillis());
    }

    /** Closed rows plus the open trip / park as of now, for the page. */
    synchronized List<EnergyModel.Trip> trips() {
        List<EnergyModel.Trip> out = new ArrayList<>(trips);
        if (trip != null) out.add(trip.frozen());
        return out;
    }

    synchronized List<EnergyModel.Park> parks() {
        List<EnergyModel.Park> out = new ArrayList<>(parks);
        if (park != null) out.add(park.frozen());
        return out;
    }

    private static void append(File file, String header, String row) {
        try {
            if (!file.isFile()) {
                File parent = file.getParentFile();
                if (parent != null) parent.mkdirs();
                Files.write(file.toPath(), (header + "\n").getBytes(StandardCharsets.UTF_8));
            }
            Files.write(file.toPath(), (row + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        } catch (IOException e) { Log.w(TAG, file.getName() + " write failed", e); }
    }

    /** energy-open.csv: "last,ts,left,soc,odo", then "trip,<trip csv>" and / or "park,<park csv>". */
    synchronized void saveOpen() {
        sinceSave = 0;
        StringBuilder b = new StringBuilder();
        b.append("last,").append(lastTs).append(',').append(Double.isFinite(lastLeft) ? Math.round(lastLeft) : "")
                .append(',').append(Double.isFinite(lastSoc) ? lastSoc : "")
                .append(',').append(Double.isFinite(lastOdo) ? lastOdo : "").append('\n');
        if (trip != null) b.append("trip,").append(trip.frozen().csv()).append('\n');
        if (park != null) b.append("park,").append(park.frozen().csv()).append('\n');
        File file = openFile(), tmp = new File(file.getPath() + ".tmp");
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.write(tmp.toPath(), b.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) { Log.w(TAG, "energy-open.csv write failed", e); }
    }

    private void load() {
        for (String line : lines(tripsFile())) { EnergyModel.Trip t = EnergyModel.Trip.parse(line); if (t != null) add(trips, t); }
        for (String line : lines(parksFile())) { EnergyModel.Park p = EnergyModel.Park.parse(line); if (p != null) add(parks, p); }
        // drives that 1.9.0 cut at every stop are joined back for the pages; trips.csv and parks.csv stay as written
        EnergyModel.Merged joined = EnergyModel.mergeShortStops(trips, parks, STOP_MS);
        trips.clear();
        trips.addAll(joined.trips);
        parks.clear();
        parks.addAll(joined.parks);
        boolean legacyCheckpoint = false;
        for (String line : lines(openFile())) {
            if (line.startsWith("last,")) {
                String[] p = line.split(",", -1);
                try {
                    legacyCheckpoint = p.length == 4;
                    lastTs = Long.parseLong(p[1]);
                    lastLeft = p.length > 2 && !p[2].isEmpty() ? Double.parseDouble(p[2]) : Double.NaN;
                    lastSoc = p.length > 3 && !p[3].isEmpty() ? Double.parseDouble(p[3]) : Double.NaN;
                    lastOdo = p.length > 4 && !p[4].isEmpty() ? Double.parseDouble(p[4]) : Double.NaN;
                } catch (NumberFormatException | ArrayIndexOutOfBoundsException ignored) { }
            } else if (line.startsWith("trip,")) {
                EnergyModel.Trip t = EnergyModel.Trip.parse(line.substring(5));
                if (t != null) {
                    trip = new OpenTrip();
                    trip.start = t.start; trip.end = t.end; trip.odoStart = t.odoStart; trip.odoEnd = t.odoEnd;
                    trip.used = t.usedWh; trip.regen = t.regenWh; trip.climate = t.climateWh; trip.therm = t.thermWh;
                    trip.leftStart = t.leftStart; trip.leftEnd = t.leftEnd; trip.socStart = t.socStart; trip.socEnd = t.socEnd;
                    trip.ratedStart = t.ratedStart; trip.ratedEnd = t.ratedEnd;
                    trip.engineKm = t.engineKm; trip.engineNet = t.engineNetWh;
                }
            } else if (line.startsWith("park,")) {
                EnergyModel.Park p = EnergyModel.Park.parse(line.substring(5));
                if (p != null) {
                    park = new OpenPark();
                    park.start = p.start; park.end = p.end; park.parkedMs = p.parkedMs; park.online = p.onlineWh;
                    park.offline = p.offlineWh; park.estimated = p.estimated; park.socStart = p.socStart; park.socEnd = p.socEnd;
                }
            }
        }
        // 1.9.1 DX11 already saved the actual CAN trip endpoint, but not the counter on the "last" line.
        if (legacyCheckpoint && VehicleProfile.usesLynk08Signals() && trip != null && trip.end == lastTs)
            lastOdo = trip.odoEnd;
    }

    private static List<String> lines(File f) {
        if (!f.isFile()) return new ArrayList<>();
        try { return Files.readAllLines(f.toPath(), StandardCharsets.UTF_8); }
        catch (IOException e) { Log.w(TAG, f.getName() + " unreadable", e); return new ArrayList<>(); }
    }
}
