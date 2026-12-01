package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

/**
 * The Battery tab's settings: the currency, the chargers with their prices, which one AC and DC charges
 * default to, charging losses, a monthly budget, the charge alert and the prompt when a charge ends. Whatever a page sends is rebuilt
 * from these keys only, with every number clamped, so the saved file never holds anything else.
 */
final class BatterySettings {
    static final List<String> CURRENCIES = Arrays.asList(
            "THB", "USD", "EUR", "GBP", "JPY", "CNY", "MYR", "SGD", "LAK", "VND", "IDR", "PHP", "INR", "AUD", "KRW");
    /** Automatic totals reset: off, every month on resetDay, or every resetMonths months on resetDay. */
    static final List<String> RESET_MODES = Arrays.asList("off", "monthly", "months");
    private static final int NAME_MAX = 40;
    private static final double PRICE_MAX = 1e6;

    private BatterySettings() { }

    /** Currency for settings never saved: THB (the EX5 owners), CNY on the Galaxy E5 (set by VehicleProfile.init). */
    static volatile String defaultCurrency = "THB";

    /** A clean copy of {@code raw}: defaults for whatever is missing, broken or out of range. */
    static String clean(String raw) {
        JSONObject in;
        try { in = new JSONObject(raw == null || raw.isEmpty() ? "{}" : raw); }
        catch (JSONException e) { in = new JSONObject(); }
        try {
            JSONObject out = new JSONObject();
            String currency = in.optString("currency", defaultCurrency);
            out.put("currency", CURRENCIES.contains(currency) ? currency : defaultCurrency);
            JSONArray chargers = new JSONArray();
            Set<String> ids = new HashSet<>();
            JSONArray list = in.optJSONArray("chargers");
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject c = list.optJSONObject(i);
                String id = c == null ? "" : c.optString("id", "");
                if (!id.matches("[a-z0-9]{1,24}") || !ids.add(id)) continue;
                String name = c.optString("name", "").trim();
                chargers.put(new JSONObject()
                        .put("id", id)
                        .put("name", name.isEmpty() ? "Charger " + (chargers.length() + 1)
                                : name.substring(0, Math.min(NAME_MAX, name.length())))
                        .put("price", clamp(c.optDouble("price", 0), 0, PRICE_MAX))
                        .put("tou", c.optBoolean("tou", false))
                        .put("peak", clamp(c.optDouble("peak", 0), 0, PRICE_MAX))
                        .put("offPeak", clamp(c.optDouble("offPeak", 0), 0, PRICE_MAX))
                        // the charger's off-peak hours (whole hours, local time; start == end: all day); unset: the region's
                        .put("offStart", hour(c, "offStart", offPeakDefault(out.optString("currency"))[0]))
                        .put("offEnd", hour(c, "offEnd", offPeakDefault(out.optString("currency"))[1]))
                        .put("weekendOff", c.has("weekendOff") ? c.optBoolean("weekendOff") : offPeakDefault(out.optString("currency"))[2] == 1));
            }
            if (chargers.length() == 0) {
                ids.add("home");
                chargers.put(new JSONObject().put("id", "home").put("name", I18n.zh() ? "家充" : "Home").put("price", 0)
                        .put("tou", false).put("peak", 0).put("offPeak", 0));
            }
            out.put("chargers", chargers);
            String first = chargers.getJSONObject(0).getString("id");
            out.put("ac", ids.contains(in.optString("ac")) ? in.optString("ac") : first);
            out.put("dc", ids.contains(in.optString("dc")) ? in.optString("dc") : first);
            out.put("lossAc", clamp(in.optDouble("lossAc", 0), 0, 50));
            out.put("lossDc", clamp(in.optDouble("lossDc", 0), 0, 50));
            out.put("budget", clamp(in.optDouble("budget", 0), 0, PRICE_MAX));
            out.put("alertSoc", (int) Math.round(clamp(in.optDouble("alertSoc", 0), 0, 100)));
            // ask for the paid amount and the charger's kWh when a charge ends (owner, 2026-12-01: off by default)
            out.put("askAfterCharge", in.optBoolean("askAfterCharge", false));
            String mode = in.optString("resetMode", "off");
            out.put("resetMode", RESET_MODES.contains(mode) ? mode : "off");
            out.put("resetDay", (int) Math.round(clamp(in.optDouble("resetDay", 1), 1, 31)));
            out.put("resetMonths", (int) Math.round(clamp(in.optDouble("resetMonths", 1), 1, 12)));
            // set by BatteryLogger when the schedule changes: totals counted before it are never auto-reset
            out.put("resetAnchor", (long) clamp(in.optDouble("resetAnchor", 0), 0, 9e15));
            return out.toString();
        } catch (JSONException e) {
            // put() only throws on NaN or infinity, which clamp() rules out
            throw new IllegalStateException(e);
        }
    }

    /** Whether to ask for the paid amount and the charger's kWh when a charge ends; from a clean() result. */
    static boolean askAfterCharge(String clean) {
        try { return new JSONObject(clean).optBoolean("askAfterCharge", false); }
        catch (JSONException e) { return false; }
    }

    /** The SOC to announce while charging, 0 when off; from a clean() result. */
    static int alertSoc(String clean) {
        try { return new JSONObject(clean).optInt("alertSoc", 0); }
        catch (JSONException e) { return 0; }
    }

    /**
     * The first automatic reset strictly after {@code base}: local midnight on resetDay (the month's last day when it
     * is shorter), then resetMonths - 1 months on for the every-N-months mode. Long.MAX_VALUE when off.
     */
    static long nextReset(long base, String clean, TimeZone tz) {
        JSONObject s;
        try { s = new JSONObject(clean); } catch (JSONException e) { return Long.MAX_VALUE; }
        String mode = s.optString("resetMode", "off");
        if (!"monthly".equals(mode) && !"months".equals(mode)) return Long.MAX_VALUE;
        int day = s.optInt("resetDay", 1);
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(base);
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.set(Calendar.DAY_OF_MONTH, Math.min(day, c.getActualMaximum(Calendar.DAY_OF_MONTH)));
        if (c.getTimeInMillis() <= base) addMonths(c, 1, day);
        if ("months".equals(mode)) addMonths(c, s.optInt("resetMonths", 1) - 1, day);
        return c.getTimeInMillis();
    }

    private static void addMonths(Calendar c, int months, int day) {
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.add(Calendar.MONTH, months);
        c.set(Calendar.DAY_OF_MONTH, Math.min(day, c.getActualMaximum(Calendar.DAY_OF_MONTH)));
    }

    /** Whether two clean() results reset on a different schedule. */
    static boolean scheduleChanged(String a, String b) {
        try {
            JSONObject x = new JSONObject(a), y = new JSONObject(b);
            for (String k : new String[]{"resetMode", "resetDay", "resetMonths"})
                if (!x.optString(k).equals(y.optString(k))) return true;
            return false;
        } catch (JSONException e) { return true; }
    }

    /**
     * {off-peak start hour, end hour, weekends off-peak 1/0} a TOU charger gets when the driver set none (owner,
     * 2026-12-01: every TOU charge was priced by the Thai rule): CNY 23:00-07:00, the common residential valley;
     * every other currency the Thai utilities' rule this app started with, on-peak weekdays 09:00-22:00.
     */
    static int[] offPeakDefault(String currency) {
        return "CNY".equals(currency) ? new int[] { 23, 7, 0 } : new int[] { 22, 9, 1 };
    }

    private static int hour(JSONObject c, String key, int fallback) {
        double v = c.optDouble(key, Double.NaN);
        return Double.isNaN(v) || v < 0 || v > 23 ? fallback : (int) Math.round(v);
    }

    /** NaN, infinities and anything outside [min, max] land on the nearest bound (NaN on min). */
    private static double clamp(double v, double min, double max) {
        return Double.isNaN(v) ? min : Math.max(min, Math.min(max, v));
    }
}
