package com.catfish.battery;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Consumption from the ledger's trips and parks (EnergyLedger), for a time window (the Charging page's 1 h .. 30 d)
 * and for the "real" range. Pure: no Android, unit tested. A trip or park that crosses the window edge counts by the
 * share of its time inside the window. A figure that does not rest on enough data is NaN and the page says
 * "collecting": driving needs DRIVE_MIN_KM, parking PARK_MIN_H.
 *
 * Range achievement: km driven / how far the car's rated-condition remaining range (DstEstimdToEmptyForDrvgElecPred)
 * fell over the same trips, so it needs no rated full range. Trips without that signal fall back to the SOC drop x the
 * estimated rated km per SOC point (RatedRangeEstimate, "≈"); trips with neither are left out of both sides.
 */
final class EnergyModel {
    static final double DRIVE_MIN_KM = 10, PARK_MIN_H = 6, SHORT_TRIP_KM = 5;
    /** The rated remaining range is whole km: under this distance its rounding swamps a trip's achievement. */
    static final double ACHIEVE_TRIP_KM = 10;
    /**
     * The real range rests on the last REAL_KM of driving within REAL_MAX_AGE_MS and needs REAL_MIN_KM of it (owner,
     * 2026-12-01: 200 km reached back months for a car driven little, into another season).
     */
    static final double REAL_KM = 100, REAL_MIN_KM = 30;
    static final long REAL_MAX_AGE_MS = 30L * 86_400_000L;

    static final class Trip {
        final long start, end;
        final double odoStart, odoEnd, usedWh, regenWh, climateWh, thermWh, leftStart, leftEnd, socStart, socEnd;
        /** The car's rated-condition remaining range (km) at the start and end; NaN where it did not say. */
        final double ratedStart, ratedEnd;
        /**
         * Plug-in hybrid: km driven and net pack Wh (out − in) while the engine ran or may have run; 0 on cars without
         * one and on rows written before 1.9.4. Driving use rests on the rest (evKm, evNetWh).
         */
        final double engineKm, engineNetWh;

        Trip(long start, long end, double odoStart, double odoEnd, double usedWh, double regenWh, double climateWh,
             double thermWh, double leftStart, double leftEnd, double socStart, double socEnd) {
            this(start, end, odoStart, odoEnd, usedWh, regenWh, climateWh, thermWh, leftStart, leftEnd, socStart, socEnd,
                    Double.NaN, Double.NaN);
        }

        Trip(long start, long end, double odoStart, double odoEnd, double usedWh, double regenWh, double climateWh,
             double thermWh, double leftStart, double leftEnd, double socStart, double socEnd, double ratedStart, double ratedEnd) {
            this(start, end, odoStart, odoEnd, usedWh, regenWh, climateWh, thermWh, leftStart, leftEnd, socStart, socEnd,
                    ratedStart, ratedEnd, 0, 0);
        }

        Trip(long start, long end, double odoStart, double odoEnd, double usedWh, double regenWh, double climateWh,
             double thermWh, double leftStart, double leftEnd, double socStart, double socEnd, double ratedStart, double ratedEnd,
             double engineKm, double engineNetWh) {
            this.start = start; this.end = end; this.odoStart = odoStart; this.odoEnd = odoEnd;
            this.usedWh = usedWh; this.regenWh = regenWh; this.climateWh = climateWh; this.thermWh = thermWh;
            this.leftStart = leftStart; this.leftEnd = leftEnd; this.socStart = socStart; this.socEnd = socEnd;
            this.ratedStart = ratedStart; this.ratedEnd = ratedEnd;
            this.engineKm = Double.isFinite(engineKm) && engineKm > 0 ? engineKm : 0;
            this.engineNetWh = Double.isFinite(engineNetWh) ? engineNetWh : 0;
        }

        /**
         * Rated km used: the SOC drop x the car's own rated km per SOC point ({@code kmPer100Soc}, fitted from its rated
         * remaining range; SOC moves in 0.05 % steps, about 0.2 km), else the drop of that whole-km remaining range
         * (±1 km at each end); NaN with neither. Owner, 2026-12-01: the whole-km drop alone put short trips far off.
         */
        double ratedDrop(double kmPer100Soc) {
            if (kmPer100Soc > 0 && Double.isFinite(socStart) && Double.isFinite(socEnd)) return (socStart - socEnd) / 100 * kmPer100Soc;
            if (Double.isFinite(ratedStart) && Double.isFinite(ratedEnd)) return ratedStart - ratedEnd;
            return Double.NaN;
        }

        /** The rated km used came from the whole-km remaining range (no fitted slope yet): shown with "≈". */
        boolean ratedCoarse(double kmPer100Soc) {
            return !(kmPer100Soc > 0 && Double.isFinite(socStart) && Double.isFinite(socEnd));
        }

        /** km driven / rated km used; NaN under ACHIEVE_TRIP_KM, without a rated drop, or with the engine in it. */
        double achievement(double kmPer100Soc) {
            double drop = ratedDrop(kmPer100Soc);
            return km() >= ACHIEVE_TRIP_KM && drop > 0 && !engineRan() ? km() / drop : Double.NaN;
        }

        /** The engine ran for part of the drive (over ENGINE_KM_MIN): its SOC drop no longer measures electric km. */
        boolean engineRan() { return engineKm > ENGINE_KM_MIN; }

        boolean hasDistance() { return Double.isFinite(odoStart) && Double.isFinite(odoEnd) && odoStart >= 0 && odoEnd >= odoStart; }

        double km() { return hasDistance() ? odoEnd - odoStart : 0; }

        /** Measured at the pack: energy out minus regen back in. */
        double netWh() { return usedWh - regenWh; }

        /** km on electricity alone: the distance less the part the engine ran for (never below 0). */
        double evKm() { return Math.max(0, km() - Math.min(engineKm, km())); }

        /** Net pack energy of the electric km: the part used while the engine ran is left out. */
        double evNetWh() { return netWh() - engineNetWh; }

        String csv() {
            return String.format(Locale.ROOT, "%d,%d,%s,%s,%.0f,%.0f,%.0f,%.0f,%s,%s,%s,%s,%s,%s,%s,%s", start, end, odometer(odoStart), odometer(odoEnd),
                    usedWh, regenWh, climateWh, thermWh, n(leftStart, 0), n(leftEnd, 0), n(socStart, 2), n(socEnd, 2),
                    n(ratedStart, 0), n(ratedEnd, 0), engineKm > 0 ? n(engineKm, 2) : "", engineNetWh != 0 ? n(engineNetWh, 0) : "");
        }

        static Trip parse(String line) {
            String[] p = line.split(",", -1);
            if (p.length < 12) return null;
            try {
                // rows written before 1.8 have 12 columns: no rated remaining range; before 1.9.4, 14: no engine split
                return new Trip(Long.parseLong(p[0]), Long.parseLong(p[1]), d(p[2]), d(p[3]), d(p[4]), d(p[5]), d(p[6]),
                        d(p[7]), d(p[8]), d(p[9]), d(p[10]), d(p[11]), p.length > 12 ? d(p[12]) : Double.NaN,
                        p.length > 13 ? d(p[13]) : Double.NaN, p.length > 14 ? d(p[14]) : 0, p.length > 15 ? d(p[15]) : 0);
            } catch (NumberFormatException header) { return null; }
        }
    }

    static final class Park {
        final long start, end, parkedMs;
        final double onlineWh, offlineWh, socStart, socEnd;
        /** The offline part came from the SOC (no BMS energy at one end of a gap): "≈". */
        final boolean estimated;

        Park(long start, long end, long parkedMs, double onlineWh, double offlineWh, boolean estimated, double socStart, double socEnd) {
            this.start = start; this.end = end; this.parkedMs = parkedMs; this.onlineWh = onlineWh; this.offlineWh = offlineWh;
            this.estimated = estimated; this.socStart = socStart; this.socEnd = socEnd;
        }

        double wh() { return onlineWh + offlineWh; }

        String csv() {
            return String.format(Locale.ROOT, "%d,%d,%d,%.0f,%.0f,%d,%s,%s", start, end, parkedMs, onlineWh, offlineWh,
                    estimated ? 1 : 0, n(socStart, 2), n(socEnd, 2));
        }

        static Park parse(String line) {
            String[] p = line.split(",", -1);
            if (p.length < 8) return null;
            try {
                return new Park(Long.parseLong(p[0]), Long.parseLong(p[1]), Long.parseLong(p[2]), d(p[3]), d(p[4]),
                        "1".equals(p[5].trim()), d(p[6]), d(p[7]));
            } catch (NumberFormatException header) { return null; }
        }
    }

    static final class Summary {
        double km, netWh, usedWh, regenWh, climateWh, parkHours, parkWh, parkSocDrop;
        /** Electric km and their net pack energy: the consumption figures rest on these (all km on a car without engine). */
        double evKm, evNetWh;
        /** Trips with a rated drop only: their km and the rated km they used. */
        double achieveKm, ratedKmUsed;
        boolean parkEstimated, ratedCoarse;
        final List<Trip> trips = new ArrayList<>(); // overlapping the window, newest first

        /** kWh/100km while driving on electricity; NaN under DRIVE_MIN_KM of it. */
        double driveKwh100() { return evKm >= DRIVE_MIN_KM ? evNetWh / evKm / 10 : Double.NaN; }

        /** Driving plus parking per 100 electric km; NaN under DRIVE_MIN_KM of it. */
        double totalKwh100() { return evKm >= DRIVE_MIN_KM ? (evNetWh + parkWh) / evKm / 10 : Double.NaN; }

        /** km the engine ran for (0 without an engine). */
        double engineKm() { return Math.max(0, km - evKm); }

        /** kWh per day parked; NaN under PARK_MIN_H. */
        double parkKwhDay() { return parkHours >= PARK_MIN_H ? parkWh / parkHours * 24 / 1000 : Double.NaN; }

        /** SOC points per day parked; NaN under PARK_MIN_H or without SOC. */
        double parkSocDay() { return parkHours >= PARK_MIN_H && Double.isFinite(parkSocDrop) ? parkSocDrop / parkHours * 24 : Double.NaN; }

        double regenShare() { return usedWh > 0 ? regenWh / usedWh : Double.NaN; }

        /** km driven / rated km used; NaN under DRIVE_MIN_KM of trips with a rated drop. */
        double achievement() { return achieveKm >= DRIVE_MIN_KM && ratedKmUsed > 0 ? achieveKm / ratedKmUsed : Double.NaN; }
    }

    static final class Recent {
        final double whPerKm, km;

        Recent(double whPerKm, double km) { this.whPerKm = whPerKm; this.km = km; }

        boolean enough() { return km >= REAL_MIN_KM && whPerKm > 0; }
    }

    private EnergyModel() { }

    /** Share of [start, end] inside [from, to]; an instant (start == end) counts fully when inside. */
    static double share(long start, long end, long from, long to) {
        if (end <= start) return start >= from && start <= to ? 1 : 0;
        long a = Math.max(start, from), b = Math.min(end, to);
        return b <= a ? 0 : (double) (b - a) / (end - start);
    }

    static Summary summarize(List<Trip> trips, List<Park> parks, long from, long to) {
        return summarize(trips, parks, from, to, 0);
    }

    /** {@code kmPer100Soc}: rated km per 100 SOC points for the SOC fallback of the achievement; 0 or NaN = none. */
    static Summary summarize(List<Trip> trips, List<Park> parks, long from, long to, double kmPer100Soc) {
        Summary s = new Summary();
        s.parkSocDrop = 0;
        for (int i = trips.size() - 1; i >= 0; i--) {
            Trip t = trips.get(i);
            double f = share(t.start, t.end, from, to);
            if (f <= 0) continue;
            s.km += f * t.km();
            s.netWh += f * t.netWh();
            s.evKm += f * t.evKm();
            s.evNetWh += f * t.evNetWh();
            s.usedWh += f * t.usedWh;
            s.regenWh += f * t.regenWh;
            s.climateWh += f * t.climateWh;
            double drop = t.ratedDrop(kmPer100Soc);
            if (Double.isFinite(drop) && t.hasDistance() && !t.engineRan()) {
                s.achieveKm += f * t.km();
                s.ratedKmUsed += f * drop;
                s.ratedCoarse |= t.ratedCoarse(kmPer100Soc);
            }
            s.trips.add(t);
        }
        boolean socKnown = true;
        for (Park p : parks) {
            double f = share(p.start, p.end, from, to);
            if (f <= 0) continue;
            s.parkHours += f * p.parkedMs / 3_600_000d;
            s.parkWh += f * p.wh();
            s.parkEstimated |= p.estimated;
            if (Double.isFinite(p.socStart) && Double.isFinite(p.socEnd)) s.parkSocDrop += f * Math.max(0, p.socStart - p.socEnd);
            else socKnown = false;
        }
        if (!socKnown) s.parkSocDrop = Double.NaN;
        return s;
    }

    /** SOC points of driving the per-point energy rests on, newest first, and the least it needs. */
    static final double FLOW_SOC_POINTS = 40, FLOW_SOC_MIN = 5;
    /** Engine km a trip may carry and still count for the range achievement (a start-up blip). */
    static final double ENGINE_KM_MIN = 0.2;

    /**
     * Pack energy per SOC point over the newest drives: Σ (used − regen) / Σ SOC drop over trips that lost at least half a
     * point, until FLOW_SOC_POINTS; NaN under FLOW_SOC_MIN. Measured where the energy leaves the pack, so it turns a
     * SOC change into the energy that actually went (parking drain, a charge while the head unit slept).
     */
    static double whPerSoc(List<Trip> trips) {
        double wh = 0, points = 0;
        for (int i = trips.size() - 1; i >= 0 && points < FLOW_SOC_POINTS; i--) {
            Trip t = trips.get(i);
            double drop = t.socStart - t.socEnd;
            if (!(drop >= 0.5) || !(t.netWh() > 0)) continue;
            wh += t.netWh();
            points += drop;
        }
        return points >= FLOW_SOC_MIN ? wh / points : Double.NaN;
    }

    /** Trips and parks after {@link #mergeShortStops}. */
    static final class Merged {
        final List<Trip> trips;
        final List<Park> parks;
        Merged(List<Trip> trips, List<Park> parks) { this.trips = trips; this.parks = parks; }
    }

    /**
     * Joins trips cut by a stop shorter than {@code stopMs} (1.9.0 read a dead Park gear on the Galaxy E5 and ended a
     * trip at every red light): consecutive trips at most stopMs apart whose odometer runs on (0-1 km between them, or
     * unknown on legacy platforms) become one, and the parks between them fold in as energy used during the drive. The files are not
     * touched; this is what the pages and the real range see. Trips and parks oldest first.
     */
    static Merged mergeShortStops(List<Trip> trips, List<Park> parks, long stopMs) {
        List<Trip> out = new ArrayList<>();
        java.util.Set<Park> folded = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        Trip cur = null;
        for (Trip t : trips) {
            if (cur != null && t.start >= cur.end && t.start - cur.end <= stopMs && runsOn(cur, t)) {
                double between = 0;
                for (Park p : parks) {
                    if (p.start >= cur.end - 15_000L && p.end <= t.start + 15_000L && p.start < t.start) { between += p.wh(); folded.add(p); }
                }
                cur = join(cur, t, between);
            } else {
                if (cur != null) out.add(cur);
                cur = t;
            }
        }
        if (cur != null) out.add(cur);
        List<Park> kept = new ArrayList<>();
        for (Park p : parks) if (!folded.contains(p)) kept.add(p);
        return new Merged(out, kept);
    }

    private static boolean runsOn(Trip a, Trip b) {
        if (!Double.isFinite(a.odoEnd) || !Double.isFinite(b.odoStart)) return true;
        double d = b.odoStart - a.odoEnd;
        return d >= 0 && d <= 1;
    }

    private static Trip join(Trip a, Trip b, double stoppedWh) {
        double odoStart = Double.isFinite(a.odoStart) ? a.odoStart : b.odoStart;
        double odoEnd = Double.isFinite(b.odoEnd) ? b.odoEnd : a.odoEnd;
        return new Trip(a.start, b.end, odoStart, odoEnd, a.usedWh + b.usedWh + stoppedWh, a.regenWh + b.regenWh,
                a.climateWh + b.climateWh, a.thermWh + b.thermWh, Double.isFinite(a.leftStart) ? a.leftStart : b.leftStart,
                Double.isFinite(b.leftEnd) ? b.leftEnd : a.leftEnd, Double.isFinite(a.socStart) ? a.socStart : b.socStart,
                Double.isFinite(b.socEnd) ? b.socEnd : a.socEnd, Double.isFinite(a.ratedStart) ? a.ratedStart : b.ratedStart,
                Double.isFinite(b.ratedEnd) ? b.ratedEnd : a.ratedEnd, a.engineKm + b.engineKm, a.engineNetWh + b.engineNetWh);
    }

    /**
     * Driving consumption over the last REAL_KM on electricity, newest trips first (short trips included: the km carries
     * them). On a plug-in hybrid the km the engine ran for and their pack energy are left out: they would put the
     * consumption too low and the real range too high.
     */
    static Recent recent(List<Trip> trips, long now) {
        double km = 0, wh = 0;
        for (int i = trips.size() - 1; i >= 0 && km < REAL_KM; i--) {
            Trip t = trips.get(i);
            if (now - t.end > REAL_MAX_AGE_MS) break;
            km += t.evKm();
            wh += t.evNetWh();
        }
        return new Recent(km > 0 ? wh / km : Double.NaN, km);
    }

    private static double d(String s) { return s == null || s.trim().isEmpty() ? Double.NaN : Double.parseDouble(s.trim()); }

    /** Preserve the physical CAN counter's tenths through an app restart. Old whole-kilometre rows still parse. */
    private static String odometer(double km) {
        return n(km, km == Math.rint(km) ? 0 : 1);
    }

    private static String n(double v, int decimals) {
        return Double.isFinite(v) ? String.format(Locale.ROOT, "%." + decimals + "f", v) : "";
    }
}
