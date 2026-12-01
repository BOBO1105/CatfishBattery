package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Prices and costs for the Charging and History pages, ported from the WebView commonScript (money, rateText,
 * chargerOf, rateOf, chargeCost, homeRate, driveCost). Reads the "settings" object of BatteryDataHub.settingsJson();
 * without it nothing is priced.
 */
final class ChargingCost {
    static final Map<String, String> CURRENCY = new LinkedHashMap<>();
    static {
        String[] pairs = { "THB", "฿", "USD", "$", "EUR", "€", "GBP", "£", "JPY", "¥", "CNY", "¥", "MYR", "RM",
                "SGD", "S$", "LAK", "₭", "VND", "₫", "IDR", "Rp", "PHP", "₱", "INR", "₹", "AUD", "A$", "KRW", "₩" };
        for (int i = 0; i < pairs.length; i += 2) CURRENCY.put(pairs[i], pairs[i + 1]);
    }

    private final JSONObject settings;
    private final TimeZone tz;
    /** Average losses (percent) from the charges with a typed charger kWh (ChargeStats); null = use the Settings value. */
    private Double measuredAc, measuredDc;

    ChargingCost(JSONObject settings, TimeZone tz) {
        this.settings = settings;
        this.tz = tz;
    }

    boolean hasSettings() { return settings != null; }

    /** Estimates use these measured losses instead of the Settings ones; null keeps the Settings value. */
    ChargingCost withMeasuredLoss(Double ac, Double dc) {
        measuredAc = ac;
        measuredDc = dc;
        return this;
    }

    /** The loss (percent) an estimate grosses up by: measured from typed kWh when there is one, else Settings. */
    double lossFor(boolean dc) {
        Double m = dc ? measuredDc : measuredAc;
        if (m != null) return m;
        return settings == null ? 0 : settings.optDouble(dc ? "lossDc" : "lossAc", 0);
    }

    /** Whether the loss for this kind comes from typed charger kWh. */
    boolean lossMeasured(boolean dc) { return (dc ? measuredDc : measuredAc) != null; }

    /** A charge's cost: the paid amount the driver typed, else the estimate from the Settings prices; null if neither. */
    static final class Cost {
        final Double value;
        final boolean paid;
        Cost(Double value, boolean paid) { this.value = value; this.paid = paid; }
    }

    Cost costOf(JSONObject session) {
        Double p = num(session, "paid");
        if (p != null) return new Cost(p, true);
        return new Cost(chargeCost(session, kwhOf(session)), false);
    }

    /** Paid amounts as they are; estimates with "≈"; "--" when unknown. */
    String costText(Cost c) {
        if (c == null || !finite(c.value)) return UiFormat.MISSING;
        return c.paid ? money(c.value) : "\u2248 " + money(c.value);
    }

    /** A number from the settings, 0 when missing. */
    double settingsNumber(String key) { return settings == null ? 0 : settings.optDouble(key, 0); }

    JSONArray settingsChargers() { return settings == null ? null : settings.optJSONArray("chargers"); }

    /** The AC or DC default charger from the settings. */
    JSONObject defaultCharger(boolean dc) {
        JSONArray list = settingsChargers();
        if (list == null || list.length() == 0) return null;
        JSONObject c = find(list, settings.optString(dc ? "dc" : "ac"));
        if (c == null) c = find(list, settings.optString("ac"));
        return c != null ? c : list.optJSONObject(0);
    }

    String symbol() {
        String s = settings == null ? null : CURRENCY.get(settings.optString("currency"));
        return s == null ? "฿" : s;
    }

    /** One decimal under 100, then whole numbers grouped like en-US; "--" when unknown. */
    String money(Double v) {
        if (!finite(v)) return UiFormat.MISSING;
        return symbol() + (Math.abs(v) < 100 ? UiFormat.fixed(v, 1, "")
                : String.format(Locale.US, "%,d", Math.round(v)).replace('-', '\u2212'));
    }

    String rateText(double rate) { return String.format(Locale.ROOT, "%.2f", rate) + " " + symbol() + "/kWh"; }

    /** The charge's charger: the driver's pick, else the default for its kind (a parked charge goes with AC). */
    JSONObject chargerOf(JSONObject session) {
        if (settings == null) return null;
        String id = str(session, "charger");
        if (id == null || id.isEmpty()) return defaultCharger("dc".equals(str(session, "type")));
        JSONArray list = settingsChargers();
        if (list == null || list.length() == 0) return null;
        JSONObject c = find(list, id);
        return c != null ? c : defaultCharger(false);
    }

    /** The Thai rule this app started with (weekdays 09:00-22:00 on-peak), for a charger without its own hours. */
    boolean offPeakAt(long ts) { return offPeakAt(ts, null); }

    /**
     * Off-peak at {@code ts} for {@code charger}: inside its off-peak hours (offStart..offEnd, local whole hours, across
     * midnight when start > end) or on a weekend when weekendOff. A charger without hours uses its currency's default.
     */
    boolean offPeakAt(long ts, JSONObject charger) {
        int[] def = BatterySettings.offPeakDefault(settings == null ? "THB" : settings.optString("currency", "THB"));
        int a = charger == null ? def[0] : charger.optInt("offStart", def[0]), b = charger == null ? def[1] : charger.optInt("offEnd", def[1]);
        boolean weekends = charger == null ? def[2] == 1 : charger.has("weekendOff") ? charger.optBoolean("weekendOff") : def[2] == 1;
        long local = ts + tz.getOffset(ts);
        int minute = (int) Math.floorMod(local, 86_400_000L) / 60_000, h = minute / 60;
        int dow = (int) Math.floorMod(Math.floorDiv(local, 86_400_000L) + 4, 7); // 1970-01-01 was a Thursday; 0 = Sunday
        if (weekends && (dow == 0 || dow == 6)) return true;
        if (a == b) return true;
        return a < b ? h >= a && h < b : h >= a || h < b;
    }

    /** Steps the TOU split walks a charge in. */
    static final long TOU_STEP_MS = 5 * 60_000L;

    /**
     * The charger's price for a charge: the flat price, or for TOU the off-peak and on-peak prices weighted by the share
     * of the charge's time in each (owner, 2026-12-01: the middle of the charge alone priced it all). Power is taken as
     * steady across the charge. A parked charge has no known time and counts as off-peak; public holidays are not known.
     */
    Double rateOf(JSONObject charger, JSONObject session) {
        if (charger == null) return null;
        if (!charger.optBoolean("tou")) return charger.optDouble("price", 0);
        double off = charger.optDouble("offPeak", 0), peak = charger.optDouble("peak", 0);
        if (session == null || session.optBoolean("parked")) return off;
        long a = session.optLong("start"), b = session.optLong("end");
        if (b <= a) return offPeakAt(a, charger) ? off : peak;
        int steps = 0, offSteps = 0;
        for (long t = a + TOU_STEP_MS / 2; t < b; t += TOU_STEP_MS, steps++) if (offPeakAt(t, charger)) offSteps++;
        if (steps == 0) return offPeakAt((a + b) / 2, charger) ? off : peak;
        double share = (double) offSteps / steps;
        return share * off + (1 - share) * peak;
    }

    /** An estimate of what a charge cost: the kWh the pack took, grossed up by the charging loss, at its charger's rate. */
    Double chargeCost(JSONObject session, Double kwh) {
        Double r = rateOf(chargerOf(session), session);
        if (!finite(kwh) || r == null || !(r > 0)) return null;
        double loss = lossFor("dc".equals(str(session, "type")));
        return kwh / (1 - loss / 100) * r;
    }

    /** Driving is priced as the energy to put back through the AC charger, off-peak when it bills by TOU. */
    Double homeRate() {
        JSONObject c = chargerOf(new JSONObject());
        if (c == null) return null;
        return c.optBoolean("tou") ? c.optDouble("offPeak", 0) : c.optDouble("price", 0);
    }

    Double driveCost(Double kwh) {
        Double r = homeRate();
        if (!finite(kwh) || r == null || !(r > 0)) return null;
        return kwh / (1 - lossFor(false) / 100) * r;
    }

    /**
     * What a charge put into the pack: the pack power the app added up while it watched the charge (steady charging
     * power, read every second), else, for a charge the head unit slept through, the change it found on waking.
     * Owner's DC charge, 2026-12-01: 17.81 kWh added up against 16.98 from the BMS's available energy, which the warm
     * pack moves.
     */
    static Double kwhOf(JSONObject s) {
        Double in = num(s, "kwhIn"), added = num(s, "kwhAdded");
        if (in != null && in > 0.1 && !s.optBoolean("parked")) return in;
        return added != null ? added : in;
    }

    /** A finite number, or null for missing / JSON null / NaN. */
    static Double num(JSONObject o, String key) {
        if (o == null || o.isNull(key)) return null;
        double v = o.optDouble(key);
        return Double.isNaN(v) || Double.isInfinite(v) ? null : v;
    }

    /** A string, or null for missing / JSON null (optString would give "null"). */
    static String str(JSONObject o, String key) {
        return o == null || o.isNull(key) ? null : o.optString(key);
    }

    static boolean finite(Double v) { return v != null && !v.isNaN() && !v.isInfinite(); }

    private static JSONObject find(JSONArray list, String id) {
        for (int i = 0; i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c != null && c.optString("id").equals(id)) return c;
        }
        return null;
    }
}
