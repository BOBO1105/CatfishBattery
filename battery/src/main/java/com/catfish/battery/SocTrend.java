package com.catfish.battery;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The SOC sparkline in the schematic's HV PACK block. Its window follows the car: since plug-in while charging (with
 * the target SOC), since leaving Park while driving (the last hour when the start was not seen), the last 24 h when
 * parked or the gear is unknown. At least 15 min wide, and the value axis at least 5 % tall so a 0.4 % drop while
 * parked does not look like a cliff. Points come from BatteryDataHub.historyJson("24h") ([ts, soc, kw, temp, diff]).
 */
final class SocTrend {
    static final int PARK = 4;
    private static final long MIN = 60_000L, HOUR = 60 * MIN;

    final String label, fromText, change, duration, delta;
    final long fromMs, toMs;
    final double[] ts, soc;
    final double lo, hi, target;

    private SocTrend(String label, String fromText, long fromMs, long toMs, double[] ts, double[] soc, double target,
                     String durationText) {
        this.label = label;
        this.fromText = fromText;
        this.fromMs = fromMs;
        this.toMs = toMs;
        this.ts = ts;
        this.soc = soc;
        this.target = target;
        double low = Arrays.stream(soc).min().orElse(0), high = Arrays.stream(soc).max().orElse(100);
        if (Double.isFinite(target)) high = Math.max(high, target);
        if (high - low < 5) {
            double mid = (high + low) / 2;
            low = mid - 2.5;
            high = mid + 2.5;
        }
        lo = Math.max(0, Math.floor(low - 1));
        hi = Math.min(100, Math.ceil(high + 1));
        if (soc.length < 2) {
            change = "";
            duration = "";
            delta = "";
            return;
        }
        double diff = soc[soc.length - 1] - soc[0];
        // round first, so a drift of -0.02 reads "+0.0 %", not "−0.0 %"
        double shown = Math.round(diff * 10) / 10.0;
        change = (shown >= 0 ? "+" : "\u2212") + String.format(Locale.ROOT, "%.1f %%", Math.abs(shown));
        duration = durationText == null ? "" : durationText;
        delta = duration.isEmpty() ? change : change + " · " + duration;
    }

    /**
     * Pure header layout for the sparkline inside [left, right]. Keeps label, SOC change and duration from ever
     * colliding: 24 h / 1 h stays single-line, charging / driving splits duration onto a neat second line right under
     * the SOC change, and overly long strings stack/scale rather than overlap.
     */
    static final class HeaderLayout {
        static final float MIN_GAP = 10f;
        static final float LABEL_SIZE = 12f, DELTA_SIZE = 13f, DURATION_SIZE = 11.5f, MIN_TEXT_SIZE = 9.5f;

        final String row1Right, row2Right;
        final float labelSize, row1RightSize, row2RightSize;
        final float row1Y, row2Y, row1Bottom, row2Bottom, row2Left, plotTop;
        final boolean hasRow2, row2Muted;

        private HeaderLayout(String row1Right, String row2Right, float labelSize, float row1RightSize,
                             float row2RightSize, float row1Y, float row2Y, float row1Bottom, float row2Bottom,
                             float row2Left, float plotTop, boolean hasRow2, boolean row2Muted) {
            this.row1Right = row1Right;
            this.row2Right = row2Right;
            this.labelSize = labelSize;
            this.row1RightSize = row1RightSize;
            this.row2RightSize = row2RightSize;
            this.row1Y = row1Y;
            this.row2Y = row2Y;
            this.row1Bottom = row1Bottom;
            this.row2Bottom = row2Bottom;
            this.row2Left = row2Left;
            this.plotTop = plotTop;
            this.hasRow2 = hasRow2;
            this.row2Muted = row2Muted;
        }

        static float fitSize(float baseSize, float measuredWidth, float maxWidth) {
            if (measuredWidth <= 0 || maxWidth <= 0 || measuredWidth <= maxWidth) return baseSize;
            return Math.max(MIN_TEXT_SIZE, baseSize * (maxWidth / measuredWidth));
        }

        static HeaderLayout compute(float left, float right, float heroTop, float defaultPlotTop,
                                    SocTrend trend, float labelW, float deltaW, float changeW, float durationW) {
            float availW = Math.max(1f, right - left);
            if (trend.duration.isEmpty() && labelW + MIN_GAP + deltaW <= availW) {
                float y1 = heroTop + 25f;
                return new HeaderLayout(trend.delta, "", LABEL_SIZE, DELTA_SIZE, 0f,
                        y1, 0f, y1 + 4f, y1 + 4f, right, defaultPlotTop, false, false);
            }
            if (!trend.duration.isEmpty() && labelW + MIN_GAP + changeW <= availW) {
                float y1 = heroTop + 22f, y2 = heroTop + 38f;
                float durSize = fitSize(DURATION_SIZE, durationW, availW);
                float drawnDurW = durationW * (durSize / DURATION_SIZE);
                return new HeaderLayout(trend.change, trend.duration, LABEL_SIZE, DELTA_SIZE, durSize,
                        y1, y2, y1 + 4f, y2 + 3f, right - drawnDurW, defaultPlotTop + 6f, true, true);
            }
            float y1 = heroTop + 22f, y2 = heroTop + 39f;
            float lSize = fitSize(LABEL_SIZE, labelW, availW);
            float dSize = fitSize(DELTA_SIZE, deltaW, availW);
            float drawnDeltaW = deltaW * (dSize / DELTA_SIZE);
            return new HeaderLayout("", trend.delta, lSize, 0f, dSize,
                    y1, y2, y1 + 4f, y2 + 4f, right - drawnDeltaW, defaultPlotTop + 6f, true, false);
        }

        /** Baseline for the target-SOC label at the left edge: above the dashed line unless it would touch the header. */
        float targetLabelY(float lineY, float left, float targetWidth) {
            float textTop = lineY - 14f;
            boolean hitsRow1 = textTop < row1Bottom + 2f;
            boolean hitsRow2 = hasRow2 && textTop < row2Bottom + 2f && left + targetWidth + 8f > row2Left;
            return (hitsRow1 || hitsRow2) ? lineY + 12f : lineY - 4f;
        }
    }

    boolean empty() { return soc.length < 2; }

    static SocTrend of(JSONObject history, JSONObject data, long now, TimeZone zone) {
        JSONObject live = history == null ? null : history.optJSONObject("live");
        JSONObject flow = data == null ? null : data.optJSONObject("flow");
        Object gearValue = data == null ? null : data.opt("gear");
        Integer gear = gearValue instanceof Number ? ((Number) gearValue).intValue() : null;
        long leftPark = data == null ? 0 : data.optLong("leftParkMs", 0);
        String label, fromText, note = "";
        long from;
        double target = Double.NaN;
        if (live != null && live.optLong("start", 0) > 0) {
            from = live.optLong("start");
            label = "SOC · " + I18n.t("THIS CHARGE");
            fromText = I18n.t("plugged") + " " + clock(from, zone);
            double t = flow == null ? Double.NaN : flow.optDouble("targetSoc", Double.NaN);
            if (t > 0 && t <= 100) target = t;
            note = UiFormat.duration((now - from) / (double) MIN);
        } else if (gear != null && gear != PARK) {
            if (leftPark > 0 && leftPark <= now) {
                from = leftPark;
                label = "SOC · " + I18n.t("THIS TRIP");
                fromText = I18n.t("left P") + " " + clock(from, zone);
                note = UiFormat.duration((now - from) / (double) MIN);
            } else {
                from = now - HOUR;
                label = "SOC · " + I18n.t("1 H");
                fromText = "\u22121 " + I18n.t("h");
            }
        } else {
            from = now - 24 * HOUR;
            label = "SOC · " + I18n.t("24 H");
            fromText = "\u221224 " + I18n.t("h");
        }
        from = Math.min(from, now - 15 * MIN);
        JSONArray points = history == null ? null : history.optJSONArray("points");
        int n = points == null ? 0 : points.length();
        double[] ts = new double[n], soc = new double[n];
        int kept = 0;
        for (int i = 0; i < n; i++) {
            JSONArray p = points.optJSONArray(i);
            if (p == null) continue;
            long t = p.optLong(0, 0);
            Object v = p.opt(1);
            if (t < from || t > now || !(v instanceof Number)) continue;
            double s = ((Number) v).doubleValue();
            if (!(s >= 0 && s <= 100)) continue;
            ts[kept] = t;
            soc[kept++] = s;
        }
        return new SocTrend(label, fromText, from, now, Arrays.copyOf(ts, kept), Arrays.copyOf(soc, kept), target, note);
    }

    private static String clock(long ms, TimeZone zone) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.ROOT);
        f.setTimeZone(zone);
        return f.format(new Date(ms));
    }
}
