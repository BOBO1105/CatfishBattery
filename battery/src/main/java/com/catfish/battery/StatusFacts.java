package com.catfish.battery;

import java.util.Map;

import org.json.JSONObject;

/**
 * The Status page facts rows and Pack header counters for one poll, from BatteryDataHub.dataJson(), with the WebView
 * drawCells/drawTemps rules, and the capacity strip: nominal, usable and remaining energy. Missing values are "--".
 */
final class StatusFacts {
    final String cellMax, cellMin, cellDelta;
    final int deltaLevel, tempMaxLevel, tempMinLevel;
    final String tempMax, tempMin, tempSpread;
    /** Under each extreme: which cell / sensor it is ("BMS" for the BMS's own max / min); under each spread: how many it covers. */
    final String cellMaxNote, cellMinNote, cellDeltaNote, tempMaxNote, tempMinNote, tempSpreadNote;
    /**
     * Capacity strip (2026-12-01, replaces the used / charged / regen / cost totals, which the Charging and Data pages
     * keep): nominal = cells x Ah x 3.2 V; usable = the BMS's window today (energy left + room to full, CAN 0x286 +
     * 0x298); remaining = the BMS's energy left (else window x SOC, "≈"). Shares are of the nominal, for the bar.
     */
    final String nominal, nominalNote, usable, usableNote, remaining, remainingNote;
    final double remainingShare, usedShare, lossShare;
    final String cellCount, sensorCount;
    final String legendVmin, legendVmax, legendTmin, legendTmax;

    private StatusFacts(Integer vMax, Integer vMin, Integer vMaxNo, Integer vMinNo, Integer tMax, Integer tMin, Integer tMaxNo,
                        Integer tMinNo, int cells, int sensors, int cellTotal, int sensorTotal, JSONObject data) {
        Integer delta = vMax != null && vMin != null && vMax >= vMin ? vMax - vMin : null;
        cellMax = StatusFormat.whole(vMax, " mV");
        cellMin = StatusFormat.whole(vMin, " mV");
        cellDelta = StatusFormat.whole(delta, " mV");
        deltaLevel = StatusFormat.deltaLevel(delta);
        Integer spread = tMax == null ? null : tMax - tMin;
        tempMax = StatusFormat.whole(tMax, " \u00b0C");
        tempMaxLevel = StatusFormat.tempLevel(tMax);
        tempMinLevel = StatusFormat.tempLevel(tMin);
        tempMin = StatusFormat.whole(tMin, " \u00b0C");
        tempSpread = StatusFormat.whole(spread, " \u00b0C");
        String bms = vMax == null ? UiFormat.MISSING : "BMS";
        cellMaxNote = vMaxNo != null ? I18n.f("Cell %d", vMaxNo) : bms;
        cellMinNote = vMinNo != null ? I18n.f("Cell %d", vMinNo) : bms;
        cellDeltaNote = cells > 0 ? I18n.f(cells == 1 ? "%d cell" : "%d cells", cells) : bms;
        tempMaxNote = tMaxNo != null ? I18n.f("Sensor %d", tMaxNo) : UiFormat.MISSING;
        tempMinNote = tMinNo != null ? I18n.f("Sensor %d", tMinNo) : UiFormat.MISSING;
        tempSpreadNote = sensors > 0 ? I18n.f(sensors == 1 ? "%d sensor" : "%d sensors", sensors) : UiFormat.MISSING;
        legendVmin = cellMin;
        legendVmax = cellMax;
        legendTmin = tempMin;
        legendTmax = tempMax;
        cellCount = cells + "/" + cellTotal + " " + I18n.t("cells");
        sensorCount = sensors + "/" + sensorTotal + " " + I18n.t("sensors");

        JSONObject v = data.optJSONObject("vehicle"), bmsData = data.optJSONObject("bms"), soh = data.optJSONObject("soh");
        Double kwh = num(v, "kwh"), ah = num(v, "ah"), seen = num(v, "seenCells");
        double nominalWh = kwh == null ? Double.NaN : kwh * 1000;
        Double left = num(bmsData, "leftWh"), room = num(bmsData, "roomWh");
        double usableWh = left != null && room != null ? left + room : num(v, "usableWh") == null ? Double.NaN : num(v, "usableWh");
        Double reported = num(data, "energyWh"), estimate = num(data, "energyEstWh");
        double remainingWh = reported != null ? reported : estimate != null ? estimate : Double.NaN;
        boolean estimated = reported == null && estimate != null;
        Double sohPct = num(bmsData, "sohPct") != null ? num(bmsData, "sohPct") : num(soh, "pct");
        nominal = kwhText(nominalWh, "");
        nominalNote = seen != null && seen > 0 && ah != null ? I18n.f("%d cells × %.1f Ah", (int) Math.round(seen), ah) : UiFormat.MISSING;
        usable = kwhText(usableWh, "");
        String ofNominal = Double.isFinite(nominalWh) && Double.isFinite(usableWh) ? I18n.f("%.0f %% of nominal", 100 * usableWh / nominalWh) : "";
        String sohText = sohPct != null ? "SOH " + UiFormat.fixed(sohPct, 1, " %") : "";
        usableNote = join(ofNominal, sohText);
        remaining = kwhText(remainingWh, estimated ? "≈ " : "");
        String ofUsable = Double.isFinite(usableWh) && Double.isFinite(remainingWh) ? I18n.f("%.0f %% of usable", 100 * remainingWh / usableWh) : "";
        remainingNote = join(ofUsable, estimated ? I18n.t("estimate") : "");
        double scale = Double.isFinite(nominalWh) ? nominalWh : usableWh;
        remainingShare = share(remainingWh, scale);
        usedShare = Double.isFinite(usableWh) && Double.isFinite(remainingWh) ? share(Math.max(0, usableWh - remainingWh), scale) : Double.NaN;
        lossShare = Double.isFinite(nominalWh) && Double.isFinite(usableWh) ? share(Math.max(0, nominalWh - usableWh), scale) : Double.NaN;
    }

    private static String kwhText(double wh, String prefix) {
        return Double.isFinite(wh) ? prefix + UiFormat.fixed(wh / 1000, 1, " kWh") : UiFormat.MISSING;
    }

    private static double share(double wh, double of) {
        return Double.isFinite(wh) && Double.isFinite(of) && of > 0 ? Math.max(0, Math.min(1, wh / of)) : Double.NaN;
    }

    private static String join(String a, String b) {
        if (a.isEmpty()) return b.isEmpty() ? UiFormat.MISSING : b;
        return b.isEmpty() ? a : a + " \u00b7 " + b;
    }

    static StatusFacts from(JSONObject data) {
        boolean live = data.optBoolean("streamConnected", false);
        Map<Integer, Integer> cells = CellsModel.cellSamples(data);
        Integer max = null, min = null, maxNo = null, minNo = null;
        for (Map.Entry<Integer, Integer> e : new java.util.TreeMap<>(cells).entrySet()) {
            int v = e.getValue();
            if (max == null || v > max) { max = v; maxNo = e.getKey(); }
            if (min == null || v < min) { min = v; minNo = e.getKey(); }
        }
        if (max == null) {
            Double bmsMax = live ? range(data, "cellMaxV", 2, 5) : null, bmsMin = live ? range(data, "cellMinV", 2, 5) : null;
            max = bmsMax == null ? null : (int) Math.round(bmsMax * 1000);
            min = bmsMin == null ? null : (int) Math.round(bmsMin * 1000);
        }
        Map<Integer, Integer> temps = CellsModel.sensorTemps(data);
        Integer tMax = null, tMin = null, tMaxNo = null, tMinNo = null;
        for (Map.Entry<Integer, Integer> e : new java.util.TreeMap<>(temps).entrySet()) {
            int v = e.getValue();
            if (tMax == null || v > tMax) { tMax = v; tMaxNo = e.getKey(); }
            if (tMin == null || v < tMin) { tMin = v; tMinNo = e.getKey(); }
        }
        int sensorTotal = data.optInt("expectedCellTempCount", CellsModel.SENSORS);
        if (sensorTotal < 1 || sensorTotal > CellsModel.SENSORS) sensorTotal = CellsModel.SENSORS;
        return new StatusFacts(max, min, maxNo, minNo, tMax, tMin, tMaxNo, tMinNo, cells.size(), temps.size(),
                SchematicData.cellCount(data), sensorTotal, data);
    }

    private static Double num(JSONObject o, String key) {
        Object v = o == null ? null : o.opt(key);
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
    }

    private static Double range(JSONObject o, String key, double lo, double hi) {
        Double d = num(o, key);
        return d == null || d < lo || d > hi ? null : d;
    }
}
