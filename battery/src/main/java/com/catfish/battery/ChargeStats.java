package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Figures from what the driver typed for each charge (paid, meterKwh in the sessions JSON). Owner, 2026-12-01: only
 * typed prices and kWh are high confidence, so the charging loss exists only where a charger's kWh was typed (none
 * typed: no loss shown at all), and a typed kWh that disagrees with the car (the pack took more than the charger gave,
 * or over {@link #LOSS_MAX} % went missing) gives no loss rather than a wrong one. Pure Java, tested on the JVM.
 */
final class ChargeStats {
    /** A charge's loss outside this band (percent) says the typed kWh does not belong to it. */
    static final double LOSS_MIN = -2, LOSS_MAX = 35;

    private ChargeStats() { }

    static Double paid(JSONObject s) { return ChargingCost.num(s, "paid"); }
    static Double meter(JSONObject s) {
        Double m = ChargingCost.num(s, "meterKwh");
        return m != null && m > 0 ? m : null;
    }
    static boolean entered(JSONObject s) { return paid(s) != null || meter(s) != null; }

    /** One charge's loss in percent (0 and up): 1 − pack kWh / charger kWh; null without a typed kWh or when they disagree. */
    static Double loss(JSONObject s) {
        Double m = meter(s), k = ChargingCost.kwhOf(s);
        if (m == null || k == null || k <= 0) return null;
        double l = (1 - k / m) * 100;
        return l >= LOSS_MIN && l <= LOSS_MAX ? Math.max(0, l) : null;
    }

    /** A typed charger kWh that does not fit the car's own figure for the charge. */
    static boolean meterOdd(JSONObject s) {
        Double m = meter(s), k = ChargingCost.kwhOf(s);
        return m != null && k != null && k > 0 && loss(s) == null;
    }

    /** The average loss of one kind of charge and how many charges it rests on. */
    static final class Loss {
        final double pct;
        final int charges;
        Loss(double pct, int charges) { this.pct = pct; this.charges = charges; }
    }

    /** 1 − Σ pack kWh / Σ charger kWh over the charges of {@code type} ("ac" / "dc") with a fitting typed kWh; null when none. */
    static Loss averageLoss(List<JSONObject> sessions, String type) {
        double pack = 0, meter = 0;
        int n = 0;
        for (JSONObject s : sessions) {
            if (!type.equals(ChargingCost.str(s, "type")) || loss(s) == null) continue;
            pack += ChargingCost.kwhOf(s);
            meter += meter(s);
            n++;
        }
        return n == 0 ? null : new Loss(Math.max(0, (1 - pack / meter) * 100), n);
    }

    /** What the typed amounts come to per kWh, and how many charges each rests on; NaN when none. */
    static final class Price {
        /** Σ paid / Σ charger kWh, over charges with both typed. */
        final double perMeterKwh;
        final int meterCharges;
        /** Σ paid / Σ pack kWh, over charges with a typed amount: what a kWh in the battery cost, losses included. */
        final double perPackKwh;
        final int paidCharges;
        Price(double perMeterKwh, int meterCharges, double perPackKwh, int paidCharges) {
            this.perMeterKwh = perMeterKwh;
            this.meterCharges = meterCharges;
            this.perPackKwh = perPackKwh;
            this.paidCharges = paidCharges;
        }
        boolean any() { return paidCharges > 0; }
    }

    static Price averagePrice(List<JSONObject> sessions) {
        double paidM = 0, meter = 0, paidP = 0, pack = 0;
        int nm = 0, np = 0;
        for (JSONObject s : sessions) {
            Double p = paid(s), m = meter(s), k = ChargingCost.kwhOf(s);
            if (p == null) continue;
            if (m != null) { paidM += p; meter += m; nm++; }
            if (k != null && k > 0) { paidP += p; pack += k; np++; }
        }
        return new Price(nm > 0 && meter > 0 ? paidM / meter : Double.NaN, nm, np > 0 && pack > 0 ? paidP / pack : Double.NaN, np);
    }

    static List<JSONObject> list(JSONArray sessions) {
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; sessions != null && i < sessions.length(); i++) {
            JSONObject s = sessions.optJSONObject(i);
            if (s != null) out.add(s);
        }
        return out;
    }

    /** The Settings-based estimates use the measured losses where there are some (ChargingCost.withMeasuredLoss). */
    static ChargingCost measured(ChargingCost cost, List<JSONObject> sessions) {
        Loss ac = averageLoss(sessions, "ac"), dc = averageLoss(sessions, "dc");
        return cost.withMeasuredLoss(ac == null ? null : ac.pct, dc == null ? null : dc.pct);
    }
}
