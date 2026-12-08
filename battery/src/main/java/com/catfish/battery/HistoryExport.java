package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * "Export all history" (owner, 2026-12-01: a detailed file shaped like the app's own storage, to hand to an AI for
 * analysis): one JSON document with every table the app keeps under battery-history/, column by column as stored,
 * with a dictionary of units and meanings, plus the recorded charges joined with what the driver typed and the figures
 * worked out from it, each marked with its confidence. Streamed, so the 10 s log (two files of up to 4 MiB) never sits
 * in memory as one string. Pure Java: tested on the JVM with a temp folder.
 */
final class HistoryExport {
    static final String FORMAT = "catfish-battery-history/1";

    /** One stored table: its file(s) in order (rotated copy first), the header, what a row is, and its columns. */
    private static final class Table {
        final String name, header, about;
        final String[] files, columns;
        Table(String name, String header, String about, String[] files, String... columns) {
            this.name = name; this.header = header; this.about = about; this.files = files; this.columns = columns;
        }
    }

    private static final Table[] TABLES = {
        new Table("battery_log", BatteryLogger.LOG_HEADER,
            "One row every 10 s while the head unit is on (gaps = asleep). Rotates at 4 MiB with one older copy, about 5 days each.",
            new String[] { "battery-log.1.csv", "battery-log.csv" },
            "ts: sample time, ms since 1970 UTC", "soc: pack state of charge from the BMS, %", "range_km: range the car shows, km",
            "energy_wh: energy left in the pack (BMS), Wh", "temp_c: pack temperature, °C", "volt_v: pack voltage, V",
            "current_a: pack current, A, + = out of the pack", "power_kw: pack power, kW, + = out of the pack",
            "cell_max_mv / cell_min_mv / cell_diff_mv: highest, lowest cell and spread (same-chemistry max on mixed packs), mV",
            "temp_max_c / temp_min_c: warmest and coolest pack sensor, °C", "lv_v: 12 V battery voltage, V",
            "soc_raw: 12 V battery state of charge from its sensor, %", "dcdc_on: DC-DC converter running, 1/0",
            "dcdc_hi_a / dcdc_lo_a: DC-DC current, HV side and 12 V side, A", "dc_charge_kw: DC charging power, kW",
            "cabin_w: cabin climate power, W", "batt_therm_w: battery heating/cooling power, W",
            "conv_w: DC-DC power the car reports, W", "isg_v / isg_a: motor inverter voltage and current (negative current = regen)",
            "tot_drive: total drive power signal as reported", "hv_cap_ah: pack capacity the BMS reports, Ah"),
        new Table("charge_sessions_raw", BatteryLogger.SESSION_HEADER,
            "One row per recorded charge as stored (see 'charges' for the same joined with typed values). Rotates at 256 KiB.",
            new String[] { "charge-sessions.csv" },
            "start_ts / end_ts: charge start and end, ms UTC (parked=1: the head unit slept; these are sleep and wake)",
            "soc_start / soc_end: pack SOC, %", "kwh_in: pack power into the pack integrated every 10 s, kWh",
            "peak_kw: highest charging power, kW", "max_temp_c: warmest pack temperature, °C", "samples: 10 s samples",
            "kwh_added: change of the BMS energy left (or SOC change x Wh per %), kWh", "type: ac / dc / empty",
            "parked: 1 when found on waking (charged while the head unit slept)"),
        new Table("charge_entries", ChargeEntries.HEADER,
            "What the driver typed, every save in order (the last row of a charge wins; both values empty = removed). High confidence.",
            new String[] { "charge-entries.csv" },
            "start_ts: the charge (charge_sessions start_ts)", "saved_ts: when typed, ms UTC",
            "paid: amount paid, in the settings currency", "meter_kwh: kWh the charger showed"),
        new Table("charger_picks", "start_ts,charger",
            "Which charger (Settings) the driver picked for a charge; the last pick wins, empty = back to the default.",
            new String[] { "charge-chargers.csv" }, "start_ts: the charge", "charger: charger id in settings.chargers"),
        new Table("trips", EnergyLedger.TRIP_HEADER,
            "One row per drive, from the 10 s samples (Energy page).", new String[] { "trips.csv" },
            "start_ts / end_ts: ms UTC", "odo_start / odo_end: odometer, km", "used_wh / regen_wh: pack energy out / back from braking, Wh",
            "climate_wh / therm_wh: cabin climate and battery thermal energy, Wh", "left_start_wh / left_end_wh: BMS energy left, Wh",
            "soc_start / soc_end: %", "rated_start_km / rated_end_km: the car's rated remaining range, km",
            "engine_km / engine_net_wh: plug-in hybrid, km and net pack Wh while the engine ran (left out of driving use)"),
        new Table("parks", EnergyLedger.PARK_HEADER,
            "One row per stop between drives: what the parked car used.", new String[] { "parks.csv" },
            "start_ts / end_ts: ms UTC", "parked_ms: duration", "online_wh: used while the head unit was on, Wh",
            "offline_wh: lost while it slept, Wh", "estimated: 1 when from SOC rather than BMS energy", "soc_start / soc_end: %"),
        new Table("soh", SohRecorder.HEADER, "Pack state of health readings (once per park, or on request).",
            new String[] { "soh.csv" }, "ts: ms UTC", "soh_pct: state of health, %", "source: where it came from (BMS CAN, BECM diagnosis)",
            "odometer_km: km", "cell_diff_mv: cell spread at the time (same-chemistry max on mixed packs), mV"),
        new Table("usable", PackEnergy.HEADER, "The BMS's usable energy window (energy left + room to full), once per park at most every 6 h.",
            new String[] { "usable.csv" }, "ts: ms UTC", "usable_wh: Wh", "soc: pack SOC at the time, %",
            "temp_c: pack temperature at the time, °C (empty before 1.9.2); the window shrinks in the cold"),
        new Table("energy_totals", BatteryLogger.TOTALS_HEADER, "Pack energy since the last reset (Settings > Totals & reset).",
            new String[] { "energy-totals.csv" }, "since_ts: last reset, ms UTC", "used_wh / charged_wh / regen_wh: Wh"),
    };

    private HistoryExport() { }

    /**
     * Writes the document. {@code meta} (app, vehicle, export time) and {@code settings} (the clean settings) go in as
     * given; {@code sessions} is BatteryLogger's sessions JSON array, {@code cost} prices the estimates.
     */
    static void write(Writer out, File dir, JSONObject meta, JSONObject settings, JSONArray sessions, ChargingCost cost,
                      TimeZone tz) throws IOException {
        out.write("{\"format\":" + JSONObject.quote(FORMAT));
        out.write(",\n\"meta\":" + (meta == null ? "{}" : meta.toString()));
        out.write(",\n\"readme\":" + JSONObject.quote(readme(tz)));
        out.write(",\n\"settings\":" + (settings == null ? "null" : settings.toString()));
        out.write(",\n\"charges\":");
        writeCharges(out, sessions, cost);
        out.write(",\n\"tables\":{");
        boolean first = true;
        for (Table t : TABLES) {
            out.write((first ? "\n" : ",\n") + JSONObject.quote(t.name) + ":{\"about\":" + JSONObject.quote(t.about));
            first = false;
            out.write(",\"files\":" + new JSONArray(java.util.Arrays.asList(t.files)));
            out.write(",\"dictionary\":" + new JSONArray(java.util.Arrays.asList(t.columns)));
            out.write(",\"columns\":" + new JSONArray(java.util.Arrays.asList(t.header.split(","))));
            out.write(",\"rows\":[");
            int n = 0;
            for (String f : t.files) n = rows(out, new File(dir, f), t.header.split(",").length, n);
            out.write("],\"rowCount\":" + n + "}");
        }
        out.write("\n}}\n");
        out.flush();
    }

    /** Every recorded charge with its typed values, the loss and cost worked out from them, and the confidence of each. */
    private static void writeCharges(Writer out, JSONArray sessions, ChargingCost cost) throws IOException {
        List<JSONObject> list = ChargeStats.list(sessions);
        out.write("[");
        for (int i = 0; i < list.size(); i++) {
            JSONObject s = list.get(i);
            JSONObject c = new JSONObject();
            try {
                for (java.util.Iterator<String> k = s.keys(); k.hasNext(); ) { String key = k.next(); c.put(key, s.opt(key)); }
                Double paid = ChargeStats.paid(s), meter = ChargeStats.meter(s), loss = ChargeStats.loss(s), pack = ChargingCost.kwhOf(s);
                c.put("packKwh", pack == null ? JSONObject.NULL : round(pack, 3));
                c.put("typed", ChargeStats.entered(s));
                c.put("lossPct", loss == null ? JSONObject.NULL : round(loss, 2));
                c.put("lossBasis", loss != null ? "typed charger kWh (high confidence)"
                        : ChargeStats.meterOdd(s) ? "typed charger kWh does not fit the car's kWh: no loss worked out" : "none typed: unknown");
                ChargingCost.Cost money = cost == null ? new ChargingCost.Cost(paid, paid != null) : cost.costOf(s);
                c.put("cost", money.value == null ? JSONObject.NULL : round(money.value, 2));
                c.put("costBasis", money.value == null ? "unknown" : money.paid ? "paid as typed (high confidence)"
                        : "estimate: kWh into the pack grossed up by the charging loss, at the Settings price (low confidence)");
                c.put("paidPerChargerKwh", paid != null && meter != null ? round(paid / meter, 4) : JSONObject.NULL);
            } catch (org.json.JSONException e) {
                throw new IOException(e);
            }
            out.write((i == 0 ? "\n" : ",\n") + c);
        }
        out.write("]");
    }

    /** The file's data rows as JSON arrays (numbers, null for empty, text otherwise); returns the running count. */
    private static int rows(Writer out, File file, int width, int count) throws IOException {
        if (!file.isFile()) return count;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            boolean header = true;
            while ((line = in.readLine()) != null) {
                if (header) { header = false; if (!line.isEmpty() && !Character.isDigit(line.charAt(0))) continue; }
                if (line.trim().isEmpty()) continue;
                String[] f = line.split(",", -1);
                StringBuilder b = new StringBuilder(count == 0 ? "\n[" : ",\n[");
                for (int i = 0; i < width; i++) {
                    if (i > 0) b.append(',');
                    b.append(i < f.length ? value(f[i]) : "null");
                }
                out.write(b.append(']').toString());
                count++;
            }
        }
        return count;
    }

    private static String value(String v) {
        String s = v.trim();
        if (s.isEmpty()) return "null";
        if (s.matches("-?\\d+(\\.\\d+)?([eE]-?\\d+)?")) return s;
        return JSONObject.quote(s);
    }

    private static double round(double v, int digits) {
        double k = Math.pow(10, digits);
        return Math.round(v * k) / k;
    }

    private static String readme(TimeZone tz) {
        return "Catfish Battery history export. Times are ms since 1970-01-01 UTC (the car's zone: " + tz.getID() + "). "
                + "'charges' is every recorded charge joined with what the driver typed (paid, meterKwh) and the figures "
                + "worked out from it: lossPct only from a typed charger kWh, cost either paid as typed (high confidence) "
                + "or an estimate from the Settings prices (low confidence); costBasis and lossBasis say which. 'tables' are "
                + "the app's stored files row by row (columns, dictionary). Missing values are null, never filled in. "
                + "Energy: + power leaves the pack. A gap in battery_log longer than a minute is the head unit asleep.";
    }

    /** The export as a String (tests; small folders only). */
    static String toString(File dir, JSONObject meta, JSONObject settings, JSONArray sessions, ChargingCost cost, TimeZone tz)
            throws IOException {
        java.io.StringWriter w = new java.io.StringWriter();
        write(w, dir, meta, settings, sessions, cost, tz);
        return w.toString();
    }

    /** "1.8.4" style text for meta, kept here so the export names its own format. */
    static String stamp(long ms, TimeZone tz) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT);
        f.setTimeZone(tz);
        return f.format(new java.util.Date(ms));
    }

    /** Reads a whole small file ("" when missing): the settings JSON for meta. */
    static String text(File f) {
        try { return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : ""; }
        catch (IOException e) { return ""; }
    }
}
