package com.catfish.battery;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Classifies per-cell voltages into either a single chemistry or a mixed-chemistry (AB) pack
 * combining lower-voltage LFP cells and higher-voltage NCM/ternary cells.
 *
 * <p>Detection is purely observed from live voltages (never hardcoded to a vehicle model) and requires
 * a wide, clean bimodal gap with at least {@link #MIN_GROUP_CELLS} cells in each group so a 1–3 cell
 * fault is never hidden as a second chemistry. Once a complete, spotless pack frame is observed, callers
 * persist the NCM cell mask per vehicle profile so classification keeps working even at low SOC when
 * NCM and LFP voltage curves converge or cross. Pure Java (JVM unit-tested, no Android dependency).
 */
final class CellChemistry {
    static final int MIN_VALID_MV = 2000;
    static final int MAX_VALID_MV = 5000;
    static final int MIN_CELL_MV = 2800;
    static final int LFP_MAX_MV = 3650;
    static final int NMC_MAX_MV = 4350;

    static final int MIN_GROUP_CELLS = 4;
    static final int MIN_TOTAL_CELLS = 16;
    static final int MIN_GAP_MV = 200;
    static final int MIN_PERSIST_GAP_MV = 250;
    static final int MIN_MEDIAN_DIFF_MV = 250;
    static final int MAX_CORE_SPREAD_MV = 60;
    static final int MAX_PERSIST_SPREAD_MV = 60;

    private static final int LFP_MEDIAN_MIN_MV = 2950;
    private static final int LFP_PLATEAU_MAX_MV = 3400;
    private static final int LFP_FULL_MAX_MV = 3580;
    private static final int NMC_MEDIAN_MIN_MV = 3680;
    private static final int NMC_FULL_MIN_MV = 3980;
    private static final int NMC_MEDIAN_MAX_MV = 4350;

    /** Raw scalar CellUMax - CellUMin sanity cap (V): allows mixed NCM (4.35 V) + LFP (2.80 V) packs. */
    static final double MAX_SCALAR_SPREAD_V = 1.8d;

    static final class Group {
        static final Group EMPTY = new Group(0, 0, 0, 0, 0, Double.NaN, 0L);

        final int count, min, max, minCell, maxCell;
        final double median;
        final long sum;

        private Group(int count, int min, int max, int minCell, int maxCell, double median, long sum) {
            this.count = count;
            this.min = min;
            this.max = max;
            this.minCell = minCell;
            this.maxCell = maxCell;
            this.median = median;
            this.sum = sum;
        }

        Integer spreadOrNull() {
            return count >= 2 ? max - min : null;
        }

        int spread() {
            return count >= 2 ? max - min : 0;
        }

        static Group of(int[] cellIds, int[] mvs, int len) {
            if (len == 0) return EMPTY;
            int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
            int minCell = 0, maxCell = 0;
            long sum = 0L;
            int[] sorted = new int[len];
            for (int i = 0; i < len; i++) {
                int c = cellIds[i], v = mvs[i];
                sorted[i] = v;
                sum += v;
                if (v < min || (v == min && c < minCell)) { min = v; minCell = c; }
                if (v > max || (v == max && c < maxCell)) { max = v; maxCell = c; }
            }
            Arrays.sort(sorted);
            double med = (sorted[(len - 1) / 2] + sorted[len / 2]) / 2.0;
            return new Group(len, min, max, minCell, maxCell, med, sum);
        }
    }

    final boolean mixed;
    final boolean persisted;
    final int cellCount;
    final double overallMedian;
    final Group all, lfp, nmc;
    private final boolean[] nmcMask; // 1-based [1..cellCount], null when !mixed

    private CellChemistry(boolean mixed, boolean persisted, int cellCount, Group all, Group lfp, Group nmc, boolean[] nmcMask) {
        this.mixed = mixed;
        this.persisted = persisted;
        this.cellCount = cellCount;
        this.overallMedian = all.median;
        this.all = all;
        this.lfp = lfp;
        this.nmc = nmc;
        this.nmcMask = nmcMask;
    }

    boolean isNmc(int cell) {
        return mixed && nmcMask != null && cell >= 1 && cell < nmcMask.length && nmcMask[cell];
    }

    double medianFor(int cell) {
        if (!mixed) return overallMedian;
        if (isNmc(cell)) return Double.isFinite(nmc.median) ? nmc.median : overallMedian;
        return Double.isFinite(lfp.median) ? lfp.median : overallMedian;
    }

    double deviation(int cell, double mv) {
        if (!Double.isFinite(mv)) return Double.NaN;
        double med = medianFor(cell);
        return Double.isFinite(med) ? mv - med : Double.NaN;
    }

    /** Per-cell absolute voltage safety bounds, chemistry-aware for mixed packs. */
    boolean outOfBounds(int cell, double mv, boolean hasLfpReference) {
        if (!Double.isFinite(mv)) return false;
        if (mixed) {
            return mv < MIN_CELL_MV || mv > (isNmc(cell) ? NMC_MAX_MV : LFP_MAX_MV);
        }
        return hasLfpReference && (mv < MIN_CELL_MV || mv > LFP_MAX_MV);
    }

    /** Same-chemistry worst spread for mixed packs (null until a group has ≥2 cells); raw max-min for single packs. */
    Integer effectiveSpreadMv() {
        if (!mixed) return all.count > 0 ? all.max - all.min : null;
        Integer l = lfp.spreadOrNull();
        Integer n = nmc.spreadOrNull();
        if (l != null && n != null) return Math.max(l, n);
        return l != null ? l : n;
    }

    /** Raw max - min across all observed cells regardless of chemistry. */
    Integer rawSpreadMv() {
        return all.count > 0 ? all.max - all.min : null;
    }

    int maskNmcCount() {
        return countMask(nmcMask, cellCount);
    }

    int maskLfpCount() {
        return mixed ? Math.max(0, cellCount - maskNmcCount()) : 0;
    }

    boolean[] copyMask() {
        return nmcMask == null ? null : Arrays.copyOf(nmcMask, nmcMask.length);
    }

    static CellChemistry analyze(Map<Integer, Integer> cells, int cellCount, boolean[] persistedNmcMask) {
        int maxId = Math.max(0, cellCount);
        if (cells == null || cells.isEmpty()) {
            return buildFromArrays(new int[0], new int[0], 0, maxId, persistedNmcMask);
        }
        int[] ids = new int[cells.size()];
        int[] mvs = new int[cells.size()];
        int n = 0;
        for (Map.Entry<Integer, Integer> e : cells.entrySet()) {
            Integer c = e.getKey(), v = e.getValue();
            if (c == null || v == null || c < 1 || v < MIN_VALID_MV || v > MAX_VALID_MV) continue;
            if (cellCount > 0 && c > cellCount) continue;
            if (c > maxId) maxId = c;
            ids[n] = c;
            mvs[n] = v;
            n++;
        }
        return buildFromArrays(ids, mvs, n, maxId, persistedNmcMask);
    }

    static CellChemistry analyze(double[] readings, boolean[] persistedNmcMask) {
        if (readings == null || readings.length == 0) {
            return buildFromArrays(new int[0], new int[0], 0, 0, persistedNmcMask);
        }
        int[] ids = new int[readings.length];
        int[] mvs = new int[readings.length];
        int n = 0;
        for (int i = 0; i < readings.length; i++) {
            double d = readings[i];
            if (!Double.isFinite(d) || d < MIN_VALID_MV || d > MAX_VALID_MV) continue;
            ids[n] = i + 1;
            mvs[n] = (int) Math.round(d);
            n++;
        }
        return buildFromArrays(ids, mvs, n, readings.length, persistedNmcMask);
    }

    static CellChemistry analyze(int[] cellVoltagesMv, boolean[] persistedNmcMask) {
        if (cellVoltagesMv == null || cellVoltagesMv.length == 0) {
            return buildFromArrays(new int[0], new int[0], 0, 0, persistedNmcMask);
        }
        int[] ids = new int[cellVoltagesMv.length];
        int[] mvs = new int[cellVoltagesMv.length];
        int n = 0;
        for (int i = 0; i < cellVoltagesMv.length; i++) {
            int v = cellVoltagesMv[i];
            if (v < MIN_VALID_MV || v > MAX_VALID_MV) continue;
            ids[n] = i + 1;
            mvs[n] = v;
            n++;
        }
        return buildFromArrays(ids, mvs, n, cellVoltagesMv.length, persistedNmcMask);
    }

    static CellChemistry analyzeSamples(List<VehicleBatteryReader.CellSample> samples, int cellCount, boolean[] persistedNmcMask) {
        int maxId = Math.max(0, cellCount);
        if (samples == null || samples.isEmpty()) {
            return buildFromArrays(new int[0], new int[0], 0, maxId, persistedNmcMask);
        }
        int[] ids = new int[samples.size()];
        int[] mvs = new int[samples.size()];
        int n = 0;
        for (int i = 0; i < samples.size(); i++) {
            VehicleBatteryReader.CellSample s = samples.get(i);
            if (s == null || s.cell < 1 || s.millivolts < MIN_VALID_MV || s.millivolts > MAX_VALID_MV) continue;
            if (cellCount > 0 && s.cell > cellCount) continue;
            if (s.cell > maxId) maxId = s.cell;
            ids[n] = s.cell;
            mvs[n] = s.millivolts;
            n++;
        }
        return buildFromArrays(ids, mvs, n, maxId, persistedNmcMask);
    }

    /**
     * Detects a spotless bimodal NCM mask suitable for persistence. Requires every cell of the pack
     * ({@code expectedCellCount >= MIN_TOTAL_CELLS}) and tight untrimmed spread in both groups so an
     * outlier cell is never persisted into the wrong chemistry group.
     */
    static boolean[] detectPersistableMask(int[] cellIds, int[] mvs, int len, int expectedCellCount) {
        if (expectedCellCount < MIN_TOTAL_CELLS || expectedCellCount > VehicleProfile.MAX_CELLS || len < expectedCellCount) {
            return null;
        }
        // Deduplicate per cell 1..expectedCellCount and ensure complete coverage.
        int[] byCell = new int[expectedCellCount + 1];
        int unique = 0;
        for (int i = 0; i < len; i++) {
            int c = cellIds[i], v = mvs[i];
            if (c < 1 || c > expectedCellCount || v < MIN_VALID_MV || v > MAX_VALID_MV) continue;
            if (byCell[c] == 0) unique++;
            byCell[c] = v;
        }
        if (unique != expectedCellCount) return null;
        int[] cleanIds = new int[expectedCellCount];
        int[] cleanMvs = new int[expectedCellCount];
        for (int c = 1; c <= expectedCellCount; c++) {
            cleanIds[c - 1] = c;
            cleanMvs[c - 1] = byCell[c];
        }
        return detectSplit(cleanIds, cleanMvs, expectedCellCount, expectedCellCount, true);
    }

    static boolean[] detectPersistableMask(int[] cellVoltagesMv) {
        if (cellVoltagesMv == null || cellVoltagesMv.length < MIN_TOTAL_CELLS || cellVoltagesMv.length > VehicleProfile.MAX_CELLS) {
            return null;
        }
        int n = cellVoltagesMv.length;
        int[] ids = new int[n];
        for (int i = 0; i < n; i++) ids[i] = i + 1;
        return detectPersistableMask(ids, cellVoltagesMv, n, n);
    }

    static boolean[] detectPersistableMask(List<VehicleBatteryReader.CellSample> samples, int expectedCellCount) {
        if (samples == null || expectedCellCount < MIN_TOTAL_CELLS || samples.size() < expectedCellCount) return null;
        int[] ids = new int[samples.size()];
        int[] mvs = new int[samples.size()];
        int n = 0;
        for (int i = 0; i < samples.size(); i++) {
            VehicleBatteryReader.CellSample s = samples.get(i);
            if (s == null) continue;
            ids[n] = s.cell;
            mvs[n] = s.millivolts;
            n++;
        }
        return detectPersistableMask(ids, mvs, n, expectedCellCount);
    }

    private static CellChemistry buildFromArrays(int[] ids, int[] mvs, int n, int cellCount, boolean[] persistedNmcMask) {
        Group all = Group.of(ids, mvs, n);
        boolean[] mask = null;
        boolean fromPersisted = false;
        if (isValidMask(persistedNmcMask, cellCount)) {
            mask = Arrays.copyOf(persistedNmcMask, cellCount + 1);
            fromPersisted = true;
        } else if (n >= MIN_TOTAL_CELLS && cellCount >= MIN_TOTAL_CELLS) {
            mask = detectSplit(ids, mvs, n, cellCount, false);
        }
        if (mask == null) {
            return new CellChemistry(false, false, cellCount, all, Group.EMPTY, Group.EMPTY, null);
        }
        int[] lIds = new int[n], lMvs = new int[n];
        int[] hIds = new int[n], hMvs = new int[n];
        int ln = 0, hn = 0;
        for (int i = 0; i < n; i++) {
            int c = ids[i];
            if (c >= 1 && c < mask.length && mask[c]) {
                hIds[hn] = c;
                hMvs[hn] = mvs[i];
                hn++;
            } else {
                lIds[ln] = c;
                lMvs[ln] = mvs[i];
                ln++;
            }
        }
        return new CellChemistry(true, fromPersisted, cellCount, all,
                Group.of(lIds, lMvs, ln), Group.of(hIds, hMvs, hn), mask);
    }

    private static boolean[] detectSplit(int[] ids, int[] mvs, int n, int cellCount, boolean strictForPersist) {
        if (n < MIN_TOTAL_CELLS || cellCount < MIN_TOTAL_CELLS) return null;
        long[] packed = new long[n];
        for (int i = 0; i < n; i++) {
            packed[i] = (((long) mvs[i]) << 20) | (ids[i] & 0xFFFFFL);
        }
        Arrays.sort(packed);
        int[] sortedMv = new int[n];
        int[] sortedId = new int[n];
        for (int i = 0; i < n; i++) {
            sortedMv[i] = (int) (packed[i] >>> 20);
            sortedId[i] = (int) (packed[i] & 0xFFFFFL);
        }
        int bestK = -1;
        int bestGap = -1;
        int minGap = strictForPersist ? MIN_PERSIST_GAP_MV : MIN_GAP_MV;
        for (int k = MIN_GROUP_CELLS; k <= n - MIN_GROUP_CELLS; k++) {
            int gap = sortedMv[k] - sortedMv[k - 1];
            if (gap < minGap) continue;
            if (!validClusterPair(sortedMv, n, k, gap, strictForPersist)) continue;
            if (gap > bestGap) {
                bestGap = gap;
                bestK = k;
            }
        }
        if (bestK < 0) return null;
        boolean[] mask = new boolean[cellCount + 1];
        for (int i = bestK; i < n; i++) {
            int c = sortedId[i];
            if (c >= 1 && c <= cellCount) mask[c] = true;
        }
        return isValidMask(mask, cellCount) ? mask : null;
    }

    private static boolean validClusterPair(int[] sortedMv, int n, int k, int gap, boolean strictForPersist) {
        double lowMed = medianSlice(sortedMv, 0, k);
        double highMed = medianSlice(sortedMv, k, n);
        if (highMed - lowMed < MIN_MEDIAN_DIFF_MV) return false;
        if (lowMed < LFP_MEDIAN_MIN_MV || lowMed > LFP_FULL_MAX_MV) return false;
        if (highMed < NMC_MEDIAN_MIN_MV || highMed > NMC_MEDIAN_MAX_MV) return false;
        // Above LFP's flat plateau (>3.40 V, near full charge), NCM must also be near full charge (≥3.98 V).
        if (lowMed > LFP_PLATEAU_MAX_MV && highMed < NMC_FULL_MIN_MV) return false;

        if (strictForPersist) {
            int lowFull = sortedMv[k - 1] - sortedMv[0];
            int highFull = sortedMv[n - 1] - sortedMv[k];
            if (lowFull > MAX_PERSIST_SPREAD_MV || highFull > MAX_PERSIST_SPREAD_MV) return false;
            return gap >= 4 * Math.max(10, Math.max(lowFull, highFull));
        }
        int lowCore = coreSpread(sortedMv, 0, k);
        int highCore = coreSpread(sortedMv, k, n);
        if (lowCore > MAX_CORE_SPREAD_MV || highCore > MAX_CORE_SPREAD_MV) return false;
        return gap >= 4 * Math.max(10, Math.max(lowCore, highCore));
    }

    private static double medianSlice(int[] sorted, int from, int to) {
        int len = to - from;
        return (sorted[from + (len - 1) / 2] + sorted[from + len / 2]) / 2.0;
    }

    private static int coreSpread(int[] sorted, int from, int to) {
        int len = to - from;
        int trim = len <= 5 ? 0 : len < 20 ? 1 : Math.min(3, len / 20);
        return sorted[to - 1 - trim] - sorted[from + trim];
    }

    static boolean isValidMask(boolean[] mask, int cellCount) {
        if (mask == null || cellCount < MIN_TOTAL_CELLS || mask.length != cellCount + 1) return false;
        int nmcCount = countMask(mask, cellCount);
        return nmcCount >= MIN_GROUP_CELLS && (cellCount - nmcCount) >= MIN_GROUP_CELLS;
    }

    static int countMask(boolean[] mask, int cellCount) {
        if (mask == null || cellCount <= 0) return 0;
        int limit = Math.min(cellCount, mask.length - 1);
        int count = 0;
        for (int c = 1; c <= limit; c++) if (mask[c]) count++;
        return count;
    }

    /** Encodes a validated mask as {@code "<cellCount>:<id-or-range>,..."} for SharedPreferences. */
    static String encodeMask(int cellCount, boolean[] mask) {
        if (!isValidMask(mask, cellCount)) return "";
        return cellCount + ":" + joinRuns(mask, cellCount, "-", ",");
    }

    /** Formats cell indices compactly for display (uses {@code a–b} for 3+ contiguous cells). */
    static String formatCellList(boolean[] mask, int cellCount) {
        if (mask == null || cellCount <= 0) return "";
        return joinRuns(mask, cellCount, "\u2013", ", ");
    }

    private static String joinRuns(boolean[] mask, int cellCount, String dash, String sep) {
        int limit = Math.min(cellCount, mask.length - 1);
        List<String> parts = new ArrayList<>();
        int c = 1;
        while (c <= limit) {
            if (!mask[c]) { c++; continue; }
            int end = c;
            while (end + 1 <= limit && mask[end + 1]) end++;
            if (end - c >= 2) {
                parts.add(c + dash + end);
            } else {
                for (int i = c; i <= end; i++) parts.add(String.valueOf(i));
            }
            c = end + 1;
        }
        return String.join(sep, parts);
    }

    static int decodeCellCount(String raw) {
        if (raw == null) return 0;
        int colon = raw.indexOf(':');
        if (colon <= 0) return 0;
        try {
            int n = Integer.parseInt(raw.substring(0, colon).trim());
            return n >= MIN_TOTAL_CELLS && n <= VehicleProfile.MAX_CELLS ? n : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static boolean[] decodeMask(String raw) {
        int cellCount = decodeCellCount(raw);
        if (cellCount == 0) return null;
        String body = raw.substring(raw.indexOf(':') + 1).trim();
        if (body.isEmpty()) return null;
        boolean[] mask = new boolean[cellCount + 1];
        try {
            for (String token : body.split(",")) {
                String t = token.trim();
                if (t.isEmpty()) continue;
                int dash = t.indexOf('-');
                if (dash > 0) {
                    int a = Integer.parseInt(t.substring(0, dash).trim());
                    int b = Integer.parseInt(t.substring(dash + 1).trim());
                    if (a < 1 || b < a || b > cellCount) return null;
                    for (int c = a; c <= b; c++) mask[c] = true;
                } else {
                    int c = Integer.parseInt(t);
                    if (c < 1 || c > cellCount) return null;
                    mask[c] = true;
                }
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return isValidMask(mask, cellCount) ? mask : null;
    }
}
