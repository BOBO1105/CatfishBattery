package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;

/**
 * Pure-JVM fusion of a read-only TCAM SSH snapshot into BatteryDataHub's dataJson.
 * Fills missing high-value fields (all cells, all pack temperature probes, pack V/I, BMS SOC, 12 V IBS health,
 * thermal loads, usable energy / SOH when reported) without overwriting verified DoIP or conflicting native readings.
 */
final class TcamFusion {
    private static final double MAX_VOLTAGE_DIFF_V = 15.0;
    private static final double MAX_CELL_MEDIAN_DIFF_MV = 350.0;
    private static final double MAX_TEMP_AVG_DIFF_C = 10.0;

    private TcamFusion() { }

    static String apply(String rawJson, TcamSnapshot snap, long nowMs) {
        if (snap == null || !snap.hasAny() || !snap.isFresh(nowMs)) return rawJson;
        try {
            JSONObject root = new JSONObject(rawJson);
            apply(root, snap, nowMs);
            return root.toString();
        } catch (Exception ignored) {
            return rawJson;
        }
    }

    static void apply(JSONObject root, TcamSnapshot snap, long nowMs) {
        if (root == null || snap == null || !snap.hasAny() || !snap.isFresh(nowMs)) return;
        try {
            root.put("tcam", snap.toJson(nowMs));
            root.put("streamConnected", true);

            JSONObject sources = root.optJSONObject("telemetrySources");
            if (sources == null) {
                sources = new JSONObject();
                root.put("telemetrySources", sources);
            }
            JSONObject signals = root.optJSONObject("signals");
            if (signals == null) {
                signals = new JSONObject();
                root.put("signals", signals);
            }
            JSONObject flow = root.optJSONObject("flow");
            if (flow == null) {
                flow = new JSONObject();
                root.put("flow", flow);
            }
            JSONObject vehicle = root.optJSONObject("vehicle");

            // 1) All cell voltages (mV) — fill when missing or fewer cells than TCAM provides (never override DoIP)
            boolean hasDoipCells = "DoIP BECM 4B2B".equals(sources.optString("cells"));
            if (!hasDoipCells && snap.cellVoltagesMv != null && snap.cellVoltagesMv.length >= 10) {
                JSONArray existing = root.optJSONArray("cells");
                int existingCount = existing == null ? 0 : existing.length();
                boolean compatible = true;
                if (existingCount >= 10) {
                    double liveMed = liveCellMedianMv(existing);
                    double tcamMed = medianInt(snap.cellVoltagesMv);
                    if (Double.isFinite(liveMed) && Math.abs(tcamMed - liveMed) > MAX_CELL_MEDIAN_DIFF_MV) {
                        compatible = false;
                    }
                }
                if (compatible && existingCount < snap.cellVoltagesMv.length) {
                    JSONArray cells = new JSONArray();
                    int minMv = Integer.MAX_VALUE, maxMv = Integer.MIN_VALUE;
                    for (int i = 0; i < snap.cellVoltagesMv.length; i++) {
                        int mv = snap.cellVoltagesMv[i];
                        if (mv < minMv) minMv = mv;
                        if (mv > maxMv) maxMv = mv;
                        cells.put(new JSONObject().put("cell", i + 1).put("millivolts", mv));
                    }
                    root.put("cells", cells);
                    root.put("expectedCellCount", snap.cellVoltagesMv.length);
                    root.put("cellMaxV", maxMv / 1000d);
                    root.put("cellMinV", minMv / 1000d);
                    sources.put("cells", "TCAM SSH");
                    sources.put("seenCells", "TCAM SSH");
                    sources.put("cellMaxV", "TCAM SSH");
                    sources.put("cellMinV", "TCAM SSH");
                    if (snap.cellMaxNo > 0) flow.put("cellMaxNo", snap.cellMaxNo);
                    if (vehicle != null) {
                        vehicle.put("cells", snap.cellVoltagesMv.length);
                        vehicle.put("seenCells", snap.cellVoltagesMv.length);
                    }
                } else if (compatible && existingCount == snap.cellVoltagesMv.length) {
                    if (root.optInt("expectedCellCount", 0) <= 0) root.put("expectedCellCount", snap.cellVoltagesMv.length);
                    if (sources.optString("cells", "").isEmpty()) sources.put("cells", "TCAM SSH");
                    if (sources.optString("seenCells", "").isEmpty()) sources.put("seenCells", "TCAM SSH");
                    if (sources.optString("cellMaxV", "").isEmpty()) sources.put("cellMaxV", "TCAM SSH");
                    if (sources.optString("cellMinV", "").isEmpty()) sources.put("cellMinV", "TCAM SSH");
                    if (snap.cellMaxNo > 0 && flow.isNull("cellMaxNo")) flow.put("cellMaxNo", snap.cellMaxNo);
                    if (vehicle != null && vehicle.optInt("seenCells", 0) <= 0) {
                        vehicle.put("cells", snap.cellVoltagesMv.length);
                        vehicle.put("seenCells", snap.cellVoltagesMv.length);
                    }
                }
            }

            // 2) All pack temperature probes (°C) — fill when missing or fewer probes (never override DoIP)
            boolean hasDoipTemps = "DoIP BECM 4B2C".equals(sources.optString("cellTemps"));
            if (!hasDoipTemps && snap.packTempsC != null && snap.packTempsC.length >= 2) {
                JSONArray existing = root.optJSONArray("cellTemps");
                int existingCount = existing == null ? 0 : existing.length();
                boolean compatible = true;
                double liveAvg = num(root, "battTempAvgC");
                if (Double.isFinite(liveAvg) && Double.isFinite(snap.hvTempAvgC)
                        && Math.abs(snap.hvTempAvgC - liveAvg) > MAX_TEMP_AVG_DIFF_C) {
                    compatible = false;
                }
                if (compatible && existingCount < snap.packTempsC.length) {
                    JSONArray temps = new JSONArray();
                    int cnt = 0;
                    for (int i = 0; i < snap.packTempsC.length; i++) {
                        double c = snap.packTempsC[i];
                        if (!Double.isFinite(c)) continue;
                        temps.put(new JSONObject().put("sensor", i + 1).put("tempC", c));
                        cnt++;
                    }
                    if (cnt > 0) {
                        root.put("cellTemps", temps);
                        root.put("expectedCellTempCount", cnt);
                        sources.put("cellTemps", "TCAM SSH");
                        sources.put("sensors", "TCAM SSH");
                        if (vehicle != null) vehicle.put("sensors", cnt);
                    }
                }
            }
            if (!hasDoipTemps && Double.isFinite(snap.hvTempAvgC) && !Double.isFinite(num(root, "battTempAvgC"))) {
                root.put("battTempAvgC", snap.hvTempAvgC);
                sources.put("battTempAvgC", "TCAM SSH");
            }
            if (!hasDoipTemps && Double.isFinite(snap.hvTempMaxC) && !Double.isFinite(num(root, "battTempMaxC"))) {
                root.put("battTempMaxC", snap.hvTempMaxC);
                sources.put("battTempMaxC", "TCAM SSH");
            }
            if (!hasDoipTemps && Double.isFinite(snap.hvTempMinC) && !Double.isFinite(num(root, "battTempMinC"))) {
                root.put("battTempMinC", snap.hvTempMinC);
                sources.put("battTempMinC", "TCAM SSH");
            }

            // 3) Pack voltage & current & derived power
            if (Double.isFinite(snap.packVoltageV)) {
                double liveV = num(root, "battVoltageV");
                if (!Double.isFinite(liveV)) {
                    root.put("battVoltageV", snap.packVoltageV);
                    sources.put("battVoltageV", "TCAM SSH");
                } else if (Math.abs(snap.packVoltageV - liveV) <= MAX_VOLTAGE_DIFF_V
                        && sources.optString("battVoltageV", "").isEmpty()) {
                    sources.put("battVoltageV", "TCAM SSH");
                }
            }
            if (Double.isFinite(snap.packCurrentA) && !Double.isFinite(num(root, "battCurrentA"))) {
                root.put("battCurrentA", snap.packCurrentA);
                sources.put("battCurrentA", "TCAM SSH");
            }
            double finalV = num(root, "battVoltageV");
            double finalA = num(root, "battCurrentA");
            if (Double.isFinite(finalV) && Double.isFinite(finalA) && !Double.isFinite(num(root, "powerKw"))) {
                root.put("powerKw", Math.round((finalV * finalA / 1000d) * 100d) / 100d);
            }

            // 4) BMS SOC (0.05 % resolution)
            if (Double.isFinite(snap.bmsSocPct)) {
                JSONObject bmsSig = signals.optJSONObject("SOC_BMS");
                if (bmsSig == null || !Double.isFinite(num(bmsSig, "v"))) {
                    signals.put("SOC_BMS", new JSONObject().put("v", snap.bmsSocPct)
                            .put("src", "TCAM SSH hvBattSoc").put("source", "TCAM SSH hvBattSoc"));
                }
                if (!Double.isFinite(num(root, "soc"))) {
                    root.put("soc", snap.bmsSocPct);
                    root.put("socSource", "TCAM SSH hvBattSoc");
                }
            }

            // 5) 12 V battery & DC-DC & HV thermal loads
            if (Double.isFinite(snap.lvVoltageV) && !Double.isFinite(num(root, "lvBatteryV"))) {
                root.put("lvBatteryV", snap.lvVoltageV);
                sources.put("lvBatteryV", "TCAM SSH");
            }
            if (Double.isFinite(snap.lvSocPct) && !Double.isFinite(num(root, "socRaw"))) {
                root.put("socRaw", snap.lvSocPct);
                sources.put("socRaw", "TCAM SSH");
            }
            if (Double.isFinite(snap.dcdcPowerW) && !Double.isFinite(num(root, "dcdcW"))) {
                root.put("dcdcW", snap.dcdcPowerW);
                sources.put("dcdcW", "TCAM SSH");
            }
            if (root.isNull("dcdcOn") && (Double.isFinite(snap.dcdcPowerW) || Double.isFinite(snap.lvVoltageV))) {
                boolean active = (Double.isFinite(snap.dcdcPowerW) && snap.dcdcPowerW > 0)
                        || (Double.isFinite(snap.lvVoltageV) && snap.lvVoltageV >= 13.2);
                root.put("dcdcOn", active);
                sources.put("dcdcOn", "TCAM SSH");
            }
            if (Double.isFinite(snap.cabinThermW) && !Double.isFinite(num(root, "cabinThermW"))) {
                root.put("cabinThermW", snap.cabinThermW);
                sources.put("cabinThermW", "TCAM SSH");
            }
            if (Double.isFinite(snap.battThermW) && !Double.isFinite(num(root, "battThermW"))) {
                root.put("battThermW", snap.battThermW);
                sources.put("battThermW", "TCAM SSH");
            }

            // 6) BMS energy left / room / capacity / SOH / SOC window (when 15 s records have been observed)
            if (Double.isFinite(snap.energyLeftWh)) {
                if (!Double.isFinite(num(root, "energyWh"))) {
                    root.put("energyWh", snap.energyLeftWh);
                    sources.put("energyWh", "TCAM SSH newenergy_15s");
                }
                JSONObject eLeftSig = signals.optJSONObject("ENERGY_LEFT");
                if (eLeftSig == null || !Double.isFinite(num(eLeftSig, "v"))) {
                    signals.put("ENERGY_LEFT", new JSONObject().put("v", snap.energyLeftWh)
                            .put("src", "TCAM SSH newenergy_15s").put("source", "TCAM SSH newenergy_15s"));
                }
                JSONObject bms = root.optJSONObject("bms");
                if (bms == null) {
                    bms = new JSONObject();
                    root.put("bms", bms);
                }
                if (!Double.isFinite(num(bms, "leftWh"))) {
                    bms.put("leftWh", Math.round(snap.energyLeftWh));
                    if (Double.isFinite(snap.energyRoomWh)) {
                        bms.put("roomWh", Math.round(snap.energyRoomWh));
                        sources.put("roomWh", "TCAM SSH newenergy_15s");
                    }
                    bms.put("ageMs", snap.timestampMs > 0 && nowMs >= snap.timestampMs ? nowMs - snap.timestampMs : 0L);
                    sources.put("bms", "TCAM SSH newenergy_15s");
                }
                if (Double.isFinite(snap.energyRoomWh)) {
                    double usable = snap.energyLeftWh + snap.energyRoomWh;
                    if (usable >= 5000 && usable <= 250_000) {
                        if (vehicle != null && !Double.isFinite(num(vehicle, "usableWh"))) {
                            vehicle.put("usableWh", Math.round(usable));
                        }
                        JSONObject usableSig = signals.optJSONObject("USABLE");
                        if (usableSig == null || !Double.isFinite(num(usableSig, "v"))) {
                            signals.put("USABLE", new JSONObject().put("v", usable)
                                    .put("src", "TCAM SSH newenergy_15s").put("source", "TCAM SSH newenergy_15s"));
                        }
                    }
                }
            }
            if (Double.isFinite(snap.hvBattCapAh)) {
                if (!Double.isFinite(num(root, "hvBattCapAh"))) {
                    root.put("hvBattCapAh", snap.hvBattCapAh);
                    sources.put("hvBattCapAh", "TCAM SSH");
                }
                if (vehicle != null && !Double.isFinite(num(vehicle, "ah"))) {
                    vehicle.put("ah", snap.hvBattCapAh);
                    if (sources.optString("hvBattCap", "").isEmpty()) {
                        sources.put("hvBattCap", "TCAM SSH newenergy_15s");
                    }
                }
            }
            if (Double.isFinite(snap.sohPct)) {
                JSONObject sohObj = root.optJSONObject("soh");
                if (sohObj == null || !Double.isFinite(num(sohObj, "pct"))) {
                    if (sohObj == null) {
                        sohObj = new JSONObject();
                        root.put("soh", sohObj);
                    }
                    sohObj.put("pct", snap.sohPct);
                    sohObj.put("source", "tcam");
                    sohObj.put("atMs", snap.timestampMs);
                    sources.put("sohPct", "TCAM SSH HvBattEgyCdn");
                }
            }
            if (Double.isFinite(snap.socLimMinPct) && Double.isFinite(snap.socLimMaxPct) && root.isNull("socWindow")) {
                root.put("socWindow", new JSONObject().put("min", snap.socLimMinPct).put("max", snap.socLimMaxPct));
                sources.put("socWindow", "TCAM SSH");
            }
            if (Double.isFinite(snap.odometerKm)) {
                JSONObject odoSig = signals.optJSONObject("ODOMETER");
                if (odoSig == null || !Double.isFinite(num(odoSig, "v"))) {
                    signals.put("ODOMETER", new JSONObject().put("v", snap.odometerKm).put("source", "TCAM SSH"));
                }
            }
        } catch (Exception ignored) { }
    }

    private static double num(JSONObject o, String key) {
        if (o == null || !(o.opt(key) instanceof Number)) return Double.NaN;
        double v = ((Number) o.opt(key)).doubleValue();
        return Double.isFinite(v) ? v : Double.NaN;
    }

    private static double liveCellMedianMv(JSONArray cells) {
        if (cells == null || cells.length() < 10) return Double.NaN;
        int[] vals = new int[cells.length()];
        int n = 0;
        for (int i = 0; i < cells.length(); i++) {
            double mv = num(cells.optJSONObject(i), "millivolts");
            if (Double.isFinite(mv) && mv >= 2000 && mv <= 5000) vals[n++] = (int) Math.round(mv);
        }
        if (n < 10) return Double.NaN;
        Arrays.sort(vals, 0, n);
        return (vals[(n - 1) / 2] + vals[n / 2]) / 2.0;
    }

    private static double medianInt(int[] a) {
        int[] copy = Arrays.copyOf(a, a.length);
        Arrays.sort(copy);
        int n = copy.length;
        return (copy[(n - 1) / 2] + copy[n / 2]) / 2.0;
    }
}
