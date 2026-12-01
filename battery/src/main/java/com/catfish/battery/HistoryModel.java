package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Text of the Charge history page, ported from the WebView chargeHistoryScript: this month against the budget, the
 * average price and all-time totals, then every charge newest first in month blocks, and the charger picker.
 * Built from BatteryDataHub.sessionsJson(); pure Java so it is tested on the JVM.
 */
final class HistoryModel {
    private final List<JSONObject> all = new ArrayList<>();
    private final JSONObject live;
    private final ChargingCost cost;
    private final long now;
    private final TimeZone tz;

    HistoryModel(JSONObject data, ChargingCost cost, long now, TimeZone tz) {
        this.now = now;
        this.tz = tz;
        JSONArray list = data == null ? null : data.optJSONArray("sessions");
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject s = list.optJSONObject(i);
            if (s != null && ChargingCost.num(s, "start") != null && ChargingCost.num(s, "end") != null) all.add(s);
        }
        JSONObject l = data == null ? null : data.optJSONObject("live");
        live = l != null && ChargingCost.num(l, "start") != null ? l : null;
        // estimates gross up by the losses measured from typed charger kWh where there are any
        this.cost = ChargeStats.measured(cost, all);
    }

    /** The recorded charge (or the live one) that started at {@code start}, or null. */
    JSONObject session(long start) {
        for (JSONObject s : all) if (s.optLong("start") == start) return s;
        return live != null && live.optLong("start") == start ? live : null;
    }

    List<JSONObject> sessions() { return all; }

    ChargingCost cost() { return cost; }

    boolean charging() { return live != null; }

    /** No charge recorded and none going on. */
    boolean isEmpty() { return all.isEmpty() && live == null; }

    /**
     * A KPI tile: label, value, a smaller unit after it, the budget bar (-1 = none) and the line under it; an estimate
     * (nothing typed behind it) shows its value quieter than a typed one.
     */
    static final class Kpi {
        final String label, value, unit, sub, barTone;
        final int barPercent;
        final boolean estimate;
        Kpi(String label, String value, String unit, int barPercent, String barTone, String sub) {
            this(label, value, unit, barPercent, barTone, sub, false);
        }
        Kpi(String label, String value, String unit, int barPercent, String barTone, String sub, boolean estimate) {
            this.label = label;
            this.value = value;
            this.unit = unit;
            this.barPercent = barPercent;
            this.barTone = barTone;
            this.sub = sub;
            this.estimate = estimate;
        }
    }

    /**
     * This month against the budget, the average price, all time, and the charging loss when some charger kWh were
     * typed (owner, 2026-12-01: no typed kWh, no loss tile). Money adds typed amounts and estimates, and says which.
     */
    List<Kpi> kpis() {
        Calendar today = ChargingModel.cal(now, tz);
        List<JSONObject> month = new ArrayList<>();
        for (JSONObject s : all) if (monthKey(s.optLong("start")) == monthKey(now)) month.add(s);
        double total = sum(all), mk = sum(month);
        Money allCost = money(all), mc = money(month);
        double budget = cost.hasSettings() ? budgetOf() : 0;
        Double share = budget > 0 && mc.total() != null ? mc.total() / budget : null;
        List<Kpi> k = new ArrayList<>();
        String split = mc.split(cost);
        k.add(new Kpi(I18n.t("This month") + " · " + (I18n.zh() ? (today.get(Calendar.MONTH) + 1) + "月"
                : ChargingModel.MONTHS[today.get(Calendar.MONTH)]), mc.text(cost),
                budget > 0 ? I18n.t("of") + " " + cost.money(budget) : "",
                budget > 0 ? (share == null ? 0 : (int) Math.min(100, Math.round(share * 100))) : -1,
                share == null ? "" : budgetTone(share),
                plural(month.size()) + " · " + kwhText(month.isEmpty() ? null : mk)
                        + (split.isEmpty() ? "" : " · " + split)
                        + (share != null ? " · " + I18n.f("%d %% of budget", Math.round(share * 100)) : ""), mc.estimateOnly()));
        k.add(priceKpi(allCost, total));
        JSONObject first = all.isEmpty() ? null : all.get(0);
        k.add(new Kpi(I18n.t("All time"), kwhText(all.isEmpty() ? null : total), plural(all.size()), -1, "",
                (allCost.total() != null ? allCost.text(cost) + " · " : "")
                        + (first != null ? I18n.t("since") + " " + ChargingModel.day(ChargingModel.cal(first.optLong("start"), tz)) : I18n.t("none yet"))));
        Kpi loss = lossKpi();
        if (loss != null) k.add(loss);
        return k;
    }

    /** Typed amounts per kWh when there are some (high confidence); else the Settings estimate, marked so. */
    private Kpi priceKpi(Money allCost, double total) {
        ChargeStats.Price p = ChargeStats.averagePrice(all);
        if (p.any()) {
            boolean meter = p.meterCharges > 0;
            String sub = meter ? I18n.f("paid ÷ charger kWh, %d typed", p.meterCharges)
                    : I18n.f("paid ÷ kWh into the pack, %d typed", p.paidCharges);
            if (meter && Double.isFinite(p.perPackKwh)) sub += " · " + I18n.f("%s per kWh stored", cost.money(p.perPackKwh));
            return new Kpi(I18n.t("Average price"), cost.money(meter ? p.perMeterKwh : p.perPackKwh), "/kWh", -1, "", sub);
        }
        Double avg = allCost.total() != null && total > 0 ? allCost.total() / total : null;
        return new Kpi(I18n.t("Average price"), avg != null ? "\u2248 " + cost.money(avg) : UiFormat.MISSING, avg != null ? "/kWh" : "", -1, "",
                I18n.t(avg != null ? "estimate from the Settings prices, losses included" : all.isEmpty() ? "" : "set prices in Settings"),
                avg != null);
    }

    /** "AC 9.2 % · DC 3.1 %" from typed charger kWh; null when none was typed. */
    private Kpi lossKpi() {
        ChargeStats.Loss ac = ChargeStats.averageLoss(all, "ac"), dc = ChargeStats.averageLoss(all, "dc");
        if (ac == null && dc == null) return null;
        StringBuilder v = new StringBuilder();
        if (ac != null) v.append("AC ").append(UiFormat.fixed(ac.pct, 1, " %"));
        if (dc != null) v.append(v.length() > 0 ? " · " : "").append("DC ").append(UiFormat.fixed(dc.pct, 1, " %"));
        int n = (ac == null ? 0 : ac.charges) + (dc == null ? 0 : dc.charges);
        return new Kpi(I18n.t("Charging loss"), v.toString(), "", -1, "", I18n.f("1 − pack kWh ÷ charger kWh, %d typed", n));
    }

    /** Money over some charges: typed amounts and estimates kept apart. */
    static final class Money {
        double paid, estimate;
        int paidCount, estimateCount;
        Double total() { return paidCount + estimateCount == 0 ? null : paid + estimate; }
        boolean estimateOnly() { return paidCount == 0 && estimateCount > 0; }
        /** The total; "≈" when any of it is an estimate. */
        String text(ChargingCost cost) {
            Double t = total();
            if (t == null) return UiFormat.MISSING;
            return estimateCount > 0 ? "\u2248 " + cost.money(t) : cost.money(t);
        }
        /** "paid ¥80 + est. ¥43" when both kinds are in; "" otherwise. */
        String split(ChargingCost cost) {
            if (paidCount == 0 || estimateCount == 0) return paidCount > 0 && estimateCount == 0 ? I18n.t("all paid as typed") : "";
            return I18n.f("paid %s", cost.money(paid)) + " + " + I18n.f("est. %s", cost.money(estimate));
        }
    }

    private Money money(List<JSONObject> list) {
        Money m = new Money();
        for (JSONObject s : list) {
            ChargingCost.Cost c = cost.costOf(s);
            if (!ChargingCost.finite(c.value)) continue;
            if (c.paid) { m.paid += c.value; m.paidCount++; } else { m.estimate += c.value; m.estimateCount++; }
        }
        return m;
    }

    /** The month against the budget: amber from 80 %, red past it. */
    static String budgetTone(double share) { return share > 1 ? "danger" : share >= 0.8 ? "warn" : ""; }

    /** One month block: "November 2026", its totals, and its charges newest first. */
    static final class Month {
        final String label, summary;
        final List<Row> rows = new ArrayList<>();
        Month(String label, String summary) {
            this.label = label;
            this.summary = summary;
        }
    }

    List<Month> months() {
        List<Month> out = new ArrayList<>();
        List<JSONObject> group = new ArrayList<>();
        int key = Integer.MIN_VALUE;
        for (int i = all.size() - 1; i >= 0; i--) {
            JSONObject s = all.get(i);
            int k = monthKey(s.optLong("start"));
            if (k != key && !group.isEmpty()) { out.add(month(group)); group = new ArrayList<>(); }
            key = k;
            group.add(s);
        }
        if (!group.isEmpty()) out.add(month(group));
        return out;
    }

    private Month month(List<JSONObject> rows) {
        Calendar c = ChargingModel.cal(rows.get(0).optLong("start"), tz);
        Money money = money(rows);
        Month m = new Month(I18n.zh() ? c.get(Calendar.YEAR) + "年" + (c.get(Calendar.MONTH) + 1) + "月"
                : ChargingModel.MONTHS[c.get(Calendar.MONTH)] + " " + c.get(Calendar.YEAR),
                plural(rows.size()) + " · " + kwhText(sum(rows)) + (money.total() != null ? " · " + money.text(cost) : ""));
        for (JSONObject s : rows) m.rows.add(row(s, false));
        return m;
    }

    /**
     * One charge row; tapping it opens the charge's form (charger, paid amount, charger kWh) for {@link #start}.
     * {@code paid}: the cost is what the driver typed; else it is an estimate. {@code meter} is the typed charger kWh
     * ("" when none), {@code loss} its loss line ("" when none, a warning when it does not fit the car).
     */
    static final class Row {
        final long start;
        final boolean live, ac, dc, chargerDefault;
        final String tag, when, sub, soc, kwh, peak, charger, cost;
        final double trackFrom, trackTo;
        boolean paid, entered, odd;
        String meter = "", loss = "";
        Row(long start, boolean live, String type, String when, String sub, String soc, double trackFrom, double trackTo,
            String kwh, String peak, String charger, boolean chargerDefault, String cost) {
            this.start = start;
            this.live = live;
            this.ac = "ac".equals(type);
            this.dc = "dc".equals(type);
            this.tag = type == null || type.isEmpty() ? "–" : type.toUpperCase(Locale.ROOT);
            this.when = when;
            this.sub = sub;
            this.soc = soc;
            this.trackFrom = trackFrom;
            this.trackTo = trackTo;
            this.kwh = kwh;
            this.peak = peak;
            this.charger = charger;
            this.chargerDefault = chargerDefault;
            this.cost = cost;
        }
    }

    Row liveRow() { return live == null ? null : row(live, true); }

    private Row row(JSONObject s, boolean isLive) {
        Double a0 = ChargingCost.num(s, "socStart"), z0 = ChargingCost.num(s, "socEnd"), peak = ChargingCost.num(s, "peakKw");
        double a = a0 == null ? 0 : a0, z = z0 == null ? a : z0;
        JSONObject ch = cost.chargerOf(s);
        String pick = ChargingCost.str(s, "charger");
        ChargingCost.Cost c = cost.costOf(s);
        Row r = new Row(s.optLong("start"), isLive, ChargingCost.str(s, "type"), when(s), sub(s, isLive),
                ChargingModel.fixed(a0, 0, "") + " → " + ChargingModel.fixed(z0, 0, " %"), Math.min(a, z), Math.max(a, z),
                "+" + kwhText(ChargingCost.kwhOf(s)), peak == null ? "" : UiFormat.fixed(peak, 0, " kW " + I18n.t("peak")),
                ch == null ? null : ch.optString("name"), pick == null || pick.isEmpty(), cost.costText(c));
        r.paid = c.paid;
        r.entered = ChargeStats.entered(s);
        Double meter = ChargeStats.meter(s), loss = ChargeStats.loss(s);
        r.meter = meter == null ? "" : UiFormat.fixed(meter, 2, " kWh");
        r.odd = ChargeStats.meterOdd(s);
        r.loss = loss != null ? I18n.t("loss") + " " + UiFormat.fixed(loss, 1, " %") : r.odd ? I18n.t("does not match the car") : "";
        return r;
    }

    private String when(JSONObject s) { return ChargingModel.when(s.optLong("start"), false, tz); }

    /** A parked charge happened between the head unit sleeping and waking: say until when, not a duration. */
    private String sub(JSONObject s, boolean isLive) {
        if (isLive) return I18n.t("charging now");
        long a = s.optLong("start"), z = s.optLong("end");
        if (!s.optBoolean("parked")) return UiFormat.duration((z - a) / 60000d);
        Calendar ca = ChargingModel.cal(a, tz), cz = ChargingModel.cal(z, tz);
        boolean sameDay = ca.get(Calendar.YEAR) == cz.get(Calendar.YEAR) && ca.get(Calendar.DAY_OF_YEAR) == cz.get(Calendar.DAY_OF_YEAR);
        return I18n.t("parked · until") + " " + (sameDay ? "" : ChargingModel.day(cz) + " ") + ChargingModel.hm(cz);
    }

    /** The charger picker: Default (the AC or DC default from Settings), then every other charger with its price. */
    static final class Picker {
        final long start;
        final String title;
        final List<Option> options = new ArrayList<>();
        Picker(long start, String title) {
            this.start = start;
            this.title = title;
        }
    }

    static final class Option {
        final String id, name, detail;
        final boolean on;
        Option(String id, String name, String detail, boolean on) {
            this.id = id;
            this.name = name;
            this.detail = detail;
            this.on = on;
        }
    }

    /** Null when the charge is gone or the settings are not loaded. */
    Picker picker(long start) {
        JSONObject s = null;
        for (JSONObject x : all) if (x.optLong("start") == start) s = x;
        if (s == null && live != null && live.optLong("start") == start) s = live;
        if (s == null || !cost.hasSettings()) return null;
        boolean dc = "dc".equals(ChargingCost.str(s, "type"));
        String pick = ChargingCost.str(s, "charger");
        if (pick == null) pick = "";
        JSONObject def = cost.defaultCharger(dc);
        String defId = def != null ? def.optString("id") : "";
        // Default already names that charger; listing it again looked like a duplicate on the fill form.
        boolean defaultOn = pick.isEmpty() || (!defId.isEmpty() && pick.equals(defId));
        Picker p = new Picker(start, I18n.t("Charger for") + " " + when(s));
        p.options.add(new Option("", I18n.t("Default") + (def != null ? " · " + def.optString("name") : ""), dc ? "DC" : "AC",
                defaultOn));
        JSONArray list = settingsChargers();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c == null) continue;
            String id = c.optString("id");
            if (!defId.isEmpty() && defId.equals(id)) continue;
            String rate = c.optBoolean("tou")
                    ? cost.rateText(c.optDouble("offPeak", 0)) + " – " + cost.rateText(c.optDouble("peak", 0))
                    : cost.rateText(c.optDouble("price", 0));
            p.options.add(new Option(id, c.optString("name"), rate, pick.equals(id)));
        }
        return p;
    }

    /** kWh with one decimal under 100, whole from 100. */
    static String kwhText(Double k) {
        return k == null ? UiFormat.MISSING : UiFormat.fixed(k, k < 100 ? 1 : 0, " kWh");
    }

    static String plural(int n) { return I18n.zh() ? n + " 次充电" : n + " charge" + (n == 1 ? "" : "s"); }

    private double budgetOf() { return Math.max(0, cost.settingsNumber("budget")); }
    private JSONArray settingsChargers() { return cost.settingsChargers(); }

    private int monthKey(long ts) {
        Calendar c = ChargingModel.cal(ts, tz);
        return c.get(Calendar.YEAR) * 12 + c.get(Calendar.MONTH);
    }

    private static double sum(List<JSONObject> list) {
        double t = 0;
        for (JSONObject s : list) { Double k = ChargingCost.kwhOf(s); if (k != null) t += k; }
        return t;
    }
}
