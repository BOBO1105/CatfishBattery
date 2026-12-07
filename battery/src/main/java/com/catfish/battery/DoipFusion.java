package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM fusion of a read-only DoIP checkup snapshot into BatteryDataHub's dataJson, with automatic
 * cross-validation and model-mismatch fallback to verified EVCC / APVP / VHAL / CAN telemetry.
 *
 * Rules:
 * - Every upgraded live metric is cross-checked against existing verified telemetry when present.
 * - Any metric whose DoIP value disagrees sharply with verified live telemetry is automatically filtered out,
 *   preserving the existing EVCC / APVP / VHAL / CAN value.
 * - If 2 or more core metrics disagree with live verified telemetry, the entire DoIP snapshot is treated as an
 *   incompatible vehicle/firmware protocol and filtered out completely (zero UI or data mutation).
 */
final class DoipFusion {
    private static final double MAX_SOH_DIFF_PCT = 15.0;
    private static final double MAX_CELL_MEDIAN_DIFF_MV = 350.0;
    private static final int MAX_CELL_COUNT_DIFF = 4;
    private static final double MAX_TEMP_AVG_DIFF_C = 8.0;
    private static final double MAX_VOLTAGE_DIFF_V = 15.0;
    private static final double MAX_ENERGY_ABS_DIFF_WH = 3000.0;
    private static final double MAX_ENERGY_REL_DIFF = 0.25;

    private DoipFusion() { }

    static final class Validation {
        final boolean sohOk;
        final boolean cellsOk;
        final boolean tempsOk;
        final boolean energyOk;
        final boolean voltageOk;
        final boolean dcdcOk;
        final int mismatchCount;
        final boolean protocolMismatch;
        final List<String> filtered;

        Validation(boolean sohOk, boolean cellsOk, boolean tempsOk, boolean energyOk, boolean voltageOk, boolean dcdcOk,
                   int mismatchCount, List<String> filtered) {
            this.sohOk = sohOk;
            this.cellsOk = cellsOk;
            this.tempsOk = tempsOk;
            this.energyOk = energyOk;
            this.voltageOk = voltageOk;
            this.dcdcOk = dcdcOk;
            this.mismatchCount = mismatchCount;
            this.protocolMismatch = mismatchCount >= 2;
            this.filtered = filtered;
        }
    }

    static String apply(String rawJson, DoipSnapshot snap, long nowMs, boolean parked) {
        if (snap == null || !snap.hasAny()) return rawJson;
        try {
            JSONObject root = new JSONObject(rawJson);
            apply(root, snap, nowMs, parked);
            return root.toString();
        } catch (Exception ignored) {
            return rawJson;
        }
    }

    /** Cross-checks a DoIP snapshot against live verified telemetry in {@code root}. */
    static Validation validate(JSONObject root, DoipSnapshot snap) {
        List<String> filtered = new ArrayList<>();
        int mismatches = 0;

        // 1) SOH vs verified CAN/BMS SOH
        boolean sohOk = Double.isFinite(snap.sohPct) && snap.sohPct > 0 && snap.sohPct <= 100;
        if (sohOk && root != null) {
            JSONObject bms = root.optJSONObject("bms");
            double liveSoh = num(bms, "sohPct");
            if (Double.isFinite(liveSoh) && liveSoh > 0 && Math.abs(snap.sohPct - liveSoh) > MAX_SOH_DIFF_PCT) {
                sohOk = false;
                mismatches++;
                filtered.add("soh");
            }
        }

        // 2) Pack voltage (4803) vs live verified battVoltageV
        boolean voltageOk = Double.isFinite(snap.packVoltageV) && snap.packVoltageV >= 100 && snap.packVoltageV <= 1000;
        if (voltageOk && root != null) {
            double liveV = num(root, "battVoltageV");
            if (Double.isFinite(liveV) && liveV >= 100 && Math.abs(snap.packVoltageV - liveV) > MAX_VOLTAGE_DIFF_V) {
                voltageOk = false;
                mismatches++;
                filtered.add("voltage");
            }
        }

        // 3) Atomic cell voltages (4B2B) vs live verified cells & pack series count
        boolean cellsOk = snap.cellVoltagesMv != null && snap.cellVoltagesMv.length >= 10;
        if (cellsOk && root != null) {
            int expected = root.optInt("expectedCellCount", 0);
            if (expected >= 10 && Math.abs(snap.cellVoltagesMv.length - expected) > MAX_CELL_COUNT_DIFF) {
                cellsOk = false;
                mismatches++;
                filtered.add("cells");
            } else {
                double liveMed = liveCellMedianMv(root.optJSONArray("cells"));
                if (Double.isFinite(liveMed)) {
                    double doipMed = medianInt(snap.cellVoltagesMv);
                    if (Math.abs(doipMed - liveMed) > MAX_CELL_MEDIAN_DIFF_MV) {
                        cellsOk = false;
                        mismatches++;
                        filtered.add("cells");
                    }
                }
            }
        }

        // 4) Pack temperatures (4B2C) vs live verified APVP temperatures
        boolean tempsOk = snap.packTempsC != null && snap.packTempsC.length >= 2;
        if (tempsOk && root != null) {
            double liveAvg = liveTempAvgC(root);
            if (Double.isFinite(liveAvg)) {
                double doipAvg = avgDouble(snap.packTempsC);
                if (Double.isFinite(doipAvg) && Math.abs(doipAvg - liveAvg) > MAX_TEMP_AVG_DIFF_C) {
                    tempsOk = false;
                    mismatches++;
                    filtered.add("temps");
                }
            }
        }

        // 5) Remaining energy (4A23) vs live verified energyWh / bms.leftWh
        boolean energyOk = Double.isFinite(snap.energyLeftWh) && snap.energyLeftWh >= 0 && snap.energyLeftWh <= 200_000;
        if (energyOk && root != null) {
            double liveWh = num(root, "energyWh");
            if (!Double.isFinite(liveWh)) liveWh = num(root.optJSONObject("bms"), "leftWh");
            if (Double.isFinite(liveWh) && liveWh >= 1000) {
                double diff = Math.abs(snap.energyLeftWh - liveWh);
                if (diff > Math.max(MAX_ENERGY_ABS_DIFF_WH, liveWh * MAX_ENERGY_REL_DIFF)) {
                    energyOk = false;
                    mismatches++;
                    filtered.add("energy");
                }
            }
        }

        // 6) DC-DC HV input power (1650/EE09) vs physical 12 V output & HV V*I bounds
        boolean dcdcOk = Double.isFinite(snap.dcdcHvPowerW) && snap.dcdcHvPowerW >= 0 && snap.dcdcHvPowerW <= 10_000;
        if (dcdcOk && root != null && Boolean.TRUE.equals(root.opt("dcdcOn"))) {
            double lv = num(root, "lvBatteryV"), loA = num(root, "dcdcLoA");
            double lvOutW = Double.isFinite(lv) && Double.isFinite(loA) && lv > 0 && loA >= 0 ? lv * loA : Double.NaN;
            double v = num(root, "battVoltageV"), hiA = num(root, "dcdcHiA");
            double liveInW = Double.isFinite(v) && Double.isFinite(hiA) && v > 0 && hiA >= 0 ? v * hiA : Double.NaN;
            if (Double.isFinite(lvOutW) && lvOutW > 20 && snap.dcdcHvPowerW < lvOutW * 0.85) {
                dcdcOk = false;
                mismatches++;
                filtered.add("dcdc");
            } else if (Double.isFinite(liveInW) && liveInW > 50) {
                double upper = Math.max(liveInW * 2.5, (Double.isFinite(lvOutW) ? lvOutW * 2.5 : 0) + 300);
                if (snap.dcdcHvPowerW > upper) {
                    dcdcOk = false;
                    mismatches++;
                    filtered.add("dcdc");
                }
            }
        }

        return new Validation(sohOk, cellsOk, tempsOk, energyOk, voltageOk, dcdcOk, mismatches, filtered);
    }

    static Validation apply(JSONObject root, DoipSnapshot snap, long nowMs, boolean parked) {
        if (root == null || snap == null || !snap.hasAny()) return null;
        try {
            Validation check = validate(root, snap);
            // Multiple core mismatches indicate an incompatible vehicle/firmware protocol: auto-filter everything
            // and keep 100 % verified EVCC / APVP / VHAL / CAN data untouched.
            if (check.protocolMismatch) return check;

            boolean freshLive = snap.isFreshForLiveFusion(nowMs, parked);
            JSONObject doipJson = snap.toJson();
            doipJson.put("ageMs", snap.timestampMs > 0 && nowMs >= snap.timestampMs ? nowMs - snap.timestampMs : 0L);
            doipJson.put("liveFusion", freshLive);
            if (!check.filtered.isEmpty()) {
                JSONArray fa = new JSONArray();
                for (String f : check.filtered) fa.put(f);
                doipJson.put("filtered", fa);
            }
            root.put("doip", doipJson);

            JSONObject sources = root.optJSONObject("telemetrySources");
            if (sources == null) {
                sources = new JSONObject();
                root.put("telemetrySources", sources);
            }

            // 1) True 0.01 % BECM SOH supersedes coarse 0.5 % CAN HvBattEgyCdn (when cross-check passes)
            if (check.sohOk) {
                JSONObject sohObj = root.optJSONObject("soh");
                if (sohObj == null) {
                    sohObj = new JSONObject();
                    root.put("soh", sohObj);
                }
                sohObj.put("pct", snap.sohPct);
                sohObj.put("source", SohRecorder.BECM);
                if (snap.timestampMs > 0) sohObj.put("atMs", snap.timestampMs);
                sources.put("sohPct", "DoIP BECM 496D");
            }

            if (!freshLive) return check;

            // 2) Atomic 116-cell voltages (4B2B): zero time skew, zero missed cells while parked
            if (check.cellsOk) {
                JSONArray cells = new JSONArray();
                int minMv = Integer.MAX_VALUE, maxMv = Integer.MIN_VALUE;
                for (int i = 0; i < snap.cellVoltagesMv.length; i++) {
                    int mv = snap.cellVoltagesMv[i];
                    if (mv < minMv) minMv = mv;
                    if (mv > maxMv) maxMv = mv;
                    cells.put(new JSONObject().put("cell", i + 1).put("millivolts", mv));
                }
                root.put("cells", cells);
                root.put("cellMaxV", maxMv / 1000d);
                root.put("cellMinV", minMv / 1000d);
                sources.put("cells", "DoIP BECM 4B2B");
                sources.put("cellMaxV", "DoIP BECM 4B2B");
                sources.put("cellMinV", "DoIP BECM 4B2B");
                JSONObject veh = root.optJSONObject("vehicle");
                if (veh != null) veh.put("seenCells", snap.cellVoltagesMv.length);
            }

            // 3) 0.01 °C 12-sensor pack temperatures (4B2C): 100x finer than integer APVP HvBattCellTInfo
            if (check.tempsOk) {
                JSONArray temps = new JSONArray();
                double minC = Double.POSITIVE_INFINITY, maxC = Double.NEGATIVE_INFINITY, sumC = 0;
                int count = 0;
                for (int i = 0; i < snap.packTempsC.length; i++) {
                    double c = snap.packTempsC[i];
                    if (!Double.isFinite(c)) continue;
                    if (c < minC) minC = c;
                    if (c > maxC) maxC = c;
                    sumC += c;
                    count++;
                    temps.put(new JSONObject().put("sensor", i + 1).put("tempC", c));
                }
                if (count > 0) {
                    root.put("cellTemps", temps);
                    root.put("battTempMaxC", Math.round(maxC * 100d) / 100d);
                    root.put("battTempMinC", Math.round(minC * 100d) / 100d);
                    root.put("battTempAvgC", Math.round((sumC / count) * 100d) / 100d);
                    sources.put("cellTemps", "DoIP BECM 4B2C");
                    sources.put("battTempMaxC", "DoIP BECM 4B2C");
                    sources.put("battTempMinC", "DoIP BECM 4B2C");
                    sources.put("battTempAvgC", "DoIP BECM 4B2C");
                    JSONObject veh = root.optJSONObject("vehicle");
                    if (veh != null) veh.put("sensors", count);
                }
            }

            // 4) 1 Wh remaining discharge energy (4A23) & 20 Wh charge room (49F6)
            if (check.energyOk) {
                root.put("energyWh", snap.energyLeftWh);
                sources.put("energyWh", "DoIP BECM 4A23");
                JSONObject bms = root.optJSONObject("bms");
                if (bms == null) {
                    bms = new JSONObject();
                    root.put("bms", bms);
                }
                bms.put("leftWh", Math.round(snap.energyLeftWh));
                if (Double.isFinite(snap.energyRoomWh)) {
                    bms.put("roomWh", Math.round(snap.energyRoomWh));
                    sources.put("roomWh", "DoIP BECM 49F6");
                }
                bms.put("ageMs", snap.timestampMs > 0 && nowMs >= snap.timestampMs ? nowMs - snap.timestampMs : 0L);
            }

            // 5) 0.01 V HV pack voltage (4803)
            if (check.voltageOk) {
                root.put("battVoltageV", snap.packVoltageV);
                sources.put("battVoltageV", "DoIP BECM 4803");
            }

            // 6) 1 W measured DC-DC HV input power (1650/EE09)
            if (check.dcdcOk) {
                root.put("dcdcHvPowerDoipW", snap.dcdcHvPowerW);
                sources.put("dcdcHvPowerDoipW", "DoIP CDD EE09");
            }
            return check;
        } catch (Exception ignored) {
            return null;
        }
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
            JSONObject c = cells.optJSONObject(i);
            double mv = num(c, "millivolts");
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

    private static double liveTempAvgC(JSONObject root) {
        double avg = num(root, "battTempAvgC");
        if (Double.isFinite(avg) && avg >= -40 && avg <= 120) return avg;
        JSONArray temps = root.optJSONArray("cellTemps");
        if (temps == null || temps.length() == 0) return Double.NaN;
        double sum = 0;
        int n = 0;
        for (int i = 0; i < temps.length(); i++) {
            double c = num(temps.optJSONObject(i), "tempC");
            if (Double.isFinite(c) && c >= -40 && c <= 120) { sum += c; n++; }
        }
        return n > 0 ? sum / n : Double.NaN;
    }

    private static double avgDouble(double[] a) {
        double sum = 0;
        int n = 0;
        for (double v : a) {
            if (Double.isFinite(v)) { sum += v; n++; }
        }
        return n > 0 ? sum / n : Double.NaN;
    }
}
