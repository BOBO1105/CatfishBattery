package com.catfish.battery;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The Health page from soh.csv: SOH against time, distance and cell spread. Rates come from a least-squares trend over
 * every reading (the BMS moves SOH in steps, so first-minus-last would swing). A rate is only shown once readings
 * cover 30 calendar days and the SOH has changed at least once (BECM readings only when there are any); before that the page says it is collecting, and offers a
 * "since new" estimate that assumes 100 % at 0 km (clearly labelled as such).
 */
final class HealthModel {
    static final int MIN_DAYS = 30;
    private static final double DAY = 86_400_000d, YEAR_DAYS = 365.2425;

    /** y = slope * x + intercept; NaN slope when x has no spread or fewer than 2 points. */
    static final class Fit {
        final double slope, intercept, r2;
        final int n;

        Fit(double slope, double intercept, double r2, int n) {
            this.slope = slope;
            this.intercept = intercept;
            this.r2 = r2;
            this.n = n;
        }
    }

    final boolean enough;
    final double latest, latestKm, perYear, per10kKm, km90;
    final String sohText, verdict, source, kmText, readAt, per10kText, perYearText, projection, collecting, sinceNew;
    final Fit byTime, byKm, byDiff;
    final double[] days, kms, diffs, pctsAll, pctsKm, pctsDiff;
    final long firstTs;
    final String roughNote;
    final int collectDays; // calendar days with a reading so far, capped at MIN_DAYS
    final List<String[]> table = new ArrayList<>(); // date, SOH, source, km, V diff; newest first

    private HealthModel(List<SohRecorder.Entry> table, long now, TimeZone zone) {
        // the trend, day count and rates use one source: BECM (0.01 %) when there is any, else TCAM SSH (0.5 %),
        // else canspi (0.5 % steps). Mixing sources turns the step between sources into a fake rate.
        List<SohRecorder.Entry> rows = new ArrayList<>();
        for (SohRecorder.Entry e : table) if (SohRecorder.BECM.equals(e.source)) rows.add(e);
        if (rows.isEmpty()) for (SohRecorder.Entry e : table) if (SohRecorder.TCAM.equals(e.source)) rows.add(e);
        if (rows.isEmpty()) rows = table;
        int n = rows.size();
        SohRecorder.Entry last = n == 0 ? null : rows.get(n - 1);
        latest = last == null ? Double.NaN : last.pct;
        double km = Double.NaN;
        for (int i = n - 1; i >= 0 && Double.isNaN(km); i--) km = rows.get(i).km;
        latestKm = km;
        sohText = last == null ? UiFormat.MISSING : SchematicReadings.soh(last.pct, last.source);
        verdict = verdict(latest);
        source = last == null ? "" : sourceName(last.source);
        kmText = km(latestKm);
        readAt = last == null ? "" : I18n.t("read") + " " + (I18n.zh() ? UiFormat.date(last.ts, zone) : date(last.ts, zone, "d MMM yyyy"));

        firstTs = n == 0 ? now : rows.get(0).ts;
        days = new double[n];
        pctsAll = new double[n];
        List<double[]> withKm = new ArrayList<>(), withDiff = new ArrayList<>();
        boolean changed = false;
        for (int i = 0; i < n; i++) {
            SohRecorder.Entry e = rows.get(i);
            days[i] = (e.ts - firstTs) / DAY;
            pctsAll[i] = e.pct;
            if (e.pct != rows.get(0).pct) changed = true;
            if (Double.isFinite(e.km)) withKm.add(new double[]{e.km, e.pct});
            if (Double.isFinite(e.cellDiffMv)) withDiff.add(new double[]{e.cellDiffMv, e.pct});
        }
        kms = column(withKm, 0);
        pctsKm = column(withKm, 1);
        diffs = column(withDiff, 0);
        pctsDiff = column(withDiff, 1);
        byTime = fit(days, pctsAll);
        byKm = fit(kms, pctsKm);
        byDiff = fit(diffs, pctsDiff);

        java.util.Set<String> readingDays = new java.util.HashSet<>(); // calendar days with a reading
        for (SohRecorder.Entry e : rows) readingDays.add(date(e.ts, zone, "yyyy-MM-dd"));
        enough = n >= 3 && readingDays.size() >= MIN_DAYS && changed;
        perYear = enough ? byTime.slope * YEAR_DAYS : Double.NaN;
        per10kKm = enough ? byKm.slope * 10_000 : Double.NaN;
        per10kText = Double.isFinite(per10kKm) ? I18n.f("about %s %% per 10,000 km", signed(per10kKm)) : "";
        perYearText = Double.isFinite(perYear) ? I18n.f("about %s %% per year", signed(perYear)) : "";
        if (Double.isFinite(per10kKm) && per10kKm < 0 && latest > 90 && Double.isFinite(latestKm)) {
            km90 = latestKm + (90 - latest) / byKm.slope;
            String year = Double.isFinite(perYear) && perYear < 0
                    ? " (" + date(now + (long) ((90 - latest) / (perYear / YEAR_DAYS) * DAY), zone, "yyyy") + ")" : "";
            projection = I18n.f("At this rate 90 %% at about %s", km(Math.round(km90 / 1000) * 1000d)) + year;
        } else {
            km90 = Double.NaN;
            projection = "";
        }
        collectDays = Math.min(MIN_DAYS, readingDays.size());
        // the trend charts always show their slope; until MIN_DAYS it is a rough figure and says so
        roughNote = enough ? "" : I18n.f("rough until %d days of readings (%d so far)", MIN_DAYS, collectDays);
        collecting = I18n.zh() ? collectDays + " / " + MIN_DAYS + " 天 · " + n + " 条读数" : collectDays + " of " + MIN_DAYS + " days · " + n
                + (n == 1 ? " reading" : " readings");
        sinceNew = last != null && Double.isFinite(latestKm) && latestKm > 1000 && latest < 100
                ? I18n.f("about %s %% per 10,000 km since new", signed((latest - 100) / latestKm * 10_000)) : "";

        for (int i = table.size() - 1; i >= 0; i--) {
            SohRecorder.Entry e = table.get(i);
            this.table.add(new String[]{date(e.ts, zone, I18n.zh() ? "M月d日 HH:mm" : "d MMM HH:mm"), SchematicReadings.soh(e.pct, e.source),
                    sourceName(e.source), km(e.km),
                    UiFormat.fixed(e.cellDiffMv, 0, " mV")});
        }
    }

    static HealthModel from(List<SohRecorder.Entry> rows, long now, TimeZone zone) {
        return new HealthModel(rows, now, zone);
    }

    static Fit fit(double[] x, double[] y) {
        int n = Math.min(x.length, y.length);
        if (n < 2) return new Fit(Double.NaN, Double.NaN, Double.NaN, n);
        double mx = 0, my = 0;
        for (int i = 0; i < n; i++) { mx += x[i]; my += y[i]; }
        mx /= n;
        my /= n;
        double sxx = 0, sxy = 0, syy = 0;
        for (int i = 0; i < n; i++) {
            sxx += (x[i] - mx) * (x[i] - mx);
            sxy += (x[i] - mx) * (y[i] - my);
            syy += (y[i] - my) * (y[i] - my);
        }
        if (sxx == 0) return new Fit(Double.NaN, Double.NaN, Double.NaN, n);
        double slope = sxy / sxx;
        return new Fit(slope, my - slope * mx, syy == 0 ? 1 : sxy * sxy / (sxx * syy), n);
    }

    /** Where a SOH reading came from, for the page: "BECM diagnostics" (DID 496D), "TCAM SSH" or "CAN bus" (HvBattEgyCdn). */
    static String sourceName(String source) {
        if (SohRecorder.BECM.equals(source)) return I18n.t("BECM diagnostics");
        if (SohRecorder.TCAM.equals(source)) return I18n.t("TCAM SSH");
        return I18n.t("CAN bus");
    }

    static String verdict(double pct) {
        if (Double.isNaN(pct)) return UiFormat.MISSING;
        return pct >= 90 ? "Healthy" : pct >= 80 ? "Normal ageing" : "Check";
    }

    private static double[] column(List<double[]> rows, int i) {
        double[] out = new double[rows.size()];
        for (int r = 0; r < out.length; r++) out[r] = rows.get(r)[i];
        return out;
    }

    private static String signed(double v) {
        return (v < 0 ? "\u2212" : "+") + String.format(Locale.ROOT, "%.1f", Math.abs(v));
    }

    private static String km(double km) {
        return Double.isFinite(km) ? String.format(Locale.US, "%,.0f km", km) : UiFormat.MISSING;
    }

    private static String date(long ms, TimeZone zone, String pattern) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(ms));
    }

    /** Pack temperatures the usable window is compared at: it shrinks in the cold and the BMS limits it when hot. */
    static final double MILD_MIN_C = 15, MILD_MAX_C = 35;

    /** {x, y} of the readings taken at MILD_MIN_C..MILD_MAX_C, or without a temperature (rows from before 1.9.2). */
    static double[][] mildOnly(java.util.List<PackEnergy.Entry> rows, double[] x, double[] y) {
        int n = 0;
        for (PackEnergy.Entry e : rows) if (mild(e.tempC)) n++;
        double[] mx = new double[n], my = new double[n];
        for (int i = 0, k = 0; i < rows.size(); i++) if (mild(rows.get(i).tempC)) { mx[k] = x[i]; my[k] = y[i]; k++; }
        return new double[][] { mx, my };
    }

    static boolean mild(double tempC) { return Double.isNaN(tempC) || tempC >= MILD_MIN_C && tempC <= MILD_MAX_C; }
}
