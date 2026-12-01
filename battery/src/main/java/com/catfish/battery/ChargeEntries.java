package com.catfish.battery;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * What the driver typed for a charge (owner, 2026-12-01): the amount paid and the kWh the charger showed. These are the
 * only high-confidence cost and charging-loss figures; every other cost is an estimate from the Settings prices.
 * charge-entries.csv is append-only ({@link #HEADER}): the last row of a charge wins, and a row with both values empty
 * removes the charge's entry, so edits and deletions keep their trail.
 */
final class ChargeEntries {
    static final String HEADER = "start_ts,saved_ts,paid,meter_kwh";
    /** Bounds of a typed value: a charge never costs more, and no charger shows more. */
    static final double PAID_MAX = 100000, KWH_MAX = 500;

    private ChargeEntries() { }

    /** One charge's typed values; NaN = left empty. */
    static final class Entry {
        final long start, savedAt;
        final double paid, meterKwh;

        Entry(long start, long savedAt, double paid, double meterKwh) {
            this.start = start;
            this.savedAt = savedAt;
            this.paid = paid;
            this.meterKwh = meterKwh;
        }

        boolean hasPaid() { return Double.isFinite(paid); }
        boolean hasMeter() { return Double.isFinite(meterKwh); }
    }

    /** Whether a pair may be saved: at least one value, each within its bounds (a free charge may cost 0). */
    static boolean valid(double paid, double meterKwh) {
        boolean p = Double.isFinite(paid), k = Double.isFinite(meterKwh);
        if (!p && !k) return false;
        if (p && !(paid >= 0 && paid <= PAID_MAX)) return false;
        return !k || meterKwh > 0 && meterKwh <= KWH_MAX;
    }

    /** A file row; NaN values are written empty (both empty = remove). */
    static String row(long start, long savedAt, double paid, double meterKwh) {
        return start + "," + savedAt + "," + field(paid) + "," + field(meterKwh);
    }

    private static String field(double v) {
        return Double.isFinite(v) ? String.format(Locale.US, "%.2f", v) : "";
    }

    /** start -> entry from the rows in file order; unreadable rows are skipped. */
    static Map<Long, Entry> read(File... files) {
        Map<Long, Entry> out = new LinkedHashMap<>();
        for (File file : files) {
            if (file == null || !file.isFile()) continue;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    String[] f = line.trim().split(",", -1);
                    if (f.length < 4 || line.startsWith("start_ts")) continue;
                    double start = parse(f[0]), at = parse(f[1]), paid = parse(f[2]), kwh = parse(f[3]);
                    if (!(start > 0)) continue;
                    if (Double.isNaN(paid) && Double.isNaN(kwh)) { out.remove((long) start); continue; }
                    if (!valid(paid, kwh)) continue;
                    out.put((long) start, new Entry((long) start, Double.isNaN(at) ? 0 : (long) at, paid, kwh));
                }
            } catch (Exception e) {
                android.util.Log.w("CFBatteryLog", "Charge entries read failed", e);
            }
        }
        return out;
    }

    private static double parse(String s) {
        if (s == null || s.isEmpty()) return Double.NaN;
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return Double.NaN; }
    }
}
