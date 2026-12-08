package com.catfish.battery;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The native Cells view model: the 118 cell tiles in the four modules (rows P1 P4 / P2 P3, the cell ranges the schematic
 * draws) and the 12 sensor tiles, banded as the WebView drawPacks/drawSensorTiles did. Pure Java so it is unit tested.
 */
final class CellsModel {
    static final int WAIT = -1, GOOD = 0, WARN = 1, DANGER = 2;
    static final int CELLS = 118, SENSORS = 12;
    /** Module names in drawing order (rows P1 P4 / P2 P3); their cell ranges come from {@link #moduleRanges(int)}. */
    static final String[] MODULE_NAMES = { "P1", "P4", "P2", "P3" };
    /** {first cell, count} per module in drawing order; 118 cells = {1,30} {90,29} {31,30} {61,29} as on the EX5. */
    static int[][] moduleRanges(int cells) {
        int[] size = VehicleProfile.modules(cells), start = VehicleProfile.moduleStarts(cells);
        return new int[][] { { start[0], size[0] }, { start[3], size[3] }, { start[1], size[1] }, { start[2], size[2] } };
    }
    static final String[] SENSOR_NAMES = { "P1", "P2", "P3", "P4", "Coolant out", "Coolant in", "B+", "B\u2212", "DC+",
            "DC\u2212", "BMS board", "Air" };

    static final class Tile {
        final String label, text, mark;
        final int band;
        /** Cell number 1-118, 0 for a sensor tile; mV from the cell's chemistry median, NaN when unknown (drives the lift). */
        final int cell;
        final double deviation;
        /** True for NCM/ternary cells in a mixed-chemistry (AB) pack; false for single-chemistry packs and sensors. */
        final boolean nmc;

        Tile(String label, String text, int band, String mark) {
            this(label, text, band, mark, 0, Double.NaN, false);
        }

        Tile(String label, String text, int band, String mark, int cell, double deviation) {
            this(label, text, band, mark, cell, deviation, false);
        }

        Tile(String label, String text, int band, String mark, int cell, double deviation, boolean nmc) {
            this.label = label;
            this.text = text;
            this.band = band;
            this.mark = mark;
            this.cell = cell;
            this.deviation = deviation;
            this.nmc = nmc;
        }
    }

    static final class Module {
        final String name, head;
        final List<Tile> tiles;

        Module(String name, String head, List<Tile> tiles) {
            this.name = name;
            this.head = head;
            this.tiles = tiles;
        }
    }

    final List<Module> modules;
    final List<Tile> sensors;
    final boolean mixed;
    final int lfpCount, nmcCount;

    private CellsModel(List<Module> modules, List<Tile> sensors, boolean mixed, int lfpCount, int nmcCount) {
        this.modules = modules;
        this.sensors = sensors;
        this.mixed = mixed;
        this.lfpCount = lfpCount;
        this.nmcCount = nmcCount;
    }

    static CellsModel from(JSONObject data) {
        int cellCount = SchematicData.cellCount(data);
        Map<Integer, Integer> cells = cellSamples(data, cellCount);
        int sensorCount = sensorCount(data);
        Map<Integer, Double> exactTemps = sensorTempsExact(data, sensorCount);
        Map<Integer, Integer> temps = new LinkedHashMap<>();
        boolean fractionalTemps = false;
        for (Map.Entry<Integer, Double> e : exactTemps.entrySet()) {
            double d = e.getValue();
            if (Math.abs(d - Math.rint(d)) > 0.005) fractionalTemps = true;
            temps.put(e.getKey(), (int) Math.round(d));
        }
        CellChemistry chem = CellChemistry.analyze(cells, cellCount, VehicleProfile.mixedNmcMask(cellCount));
        Marks cellMarks = null, lfpMarks = null, nmcMarks = null;
        if (chem.mixed) {
            Map<Integer, Integer> lfpVals = new LinkedHashMap<>(), nmcVals = new LinkedHashMap<>();
            for (Map.Entry<Integer, Integer> e : cells.entrySet()) {
                if (chem.isNmc(e.getKey())) nmcVals.put(e.getKey(), e.getValue());
                else lfpVals.put(e.getKey(), e.getValue());
            }
            lfpMarks = new Marks(lfpVals);
            nmcMarks = new Marks(nmcVals);
        } else {
            cellMarks = new Marks(cells);
        }
        List<Module> modules = new ArrayList<>();
        int[][] ranges = moduleRanges(cellCount);
        for (int m = 0; m < MODULE_NAMES.length; m++) {
            int first = ranges[m][0], count = ranges[m][1];
            if (count == 0) continue;
            int last = first + count - 1;
            List<Tile> tiles = new ArrayList<>();
            int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE, seen = 0;
            int lMin = Integer.MAX_VALUE, lMax = Integer.MIN_VALUE, lSeen = 0;
            int nMin = Integer.MAX_VALUE, nMax = Integer.MIN_VALUE, nSeen = 0;
            long sum = 0, lSum = 0, nSum = 0;
            for (int c = first; c <= last; c++) {
                Integer v = cells.get(c);
                boolean isNmc = chem.isNmc(c);
                if (v != null) {
                    seen++;
                    sum += v;
                    min = Math.min(min, v);
                    max = Math.max(max, v);
                    if (chem.mixed) {
                        if (isNmc) { nSeen++; nSum += v; nMin = Math.min(nMin, v); nMax = Math.max(nMax, v); }
                        else { lSeen++; lSum += v; lMin = Math.min(lMin, v); lMax = Math.max(lMax, v); }
                    }
                }
                String mark = chem.mixed ? (isNmc ? nmcMarks.of(v) : lfpMarks.of(v)) : cellMarks.of(v);
                tiles.add(new Tile(String.valueOf(c), v == null ? UiFormat.MISSING : String.valueOf(v),
                        v == null ? WAIT : cellBand(c, v, chem), mark, c,
                        v == null ? Double.NaN : chem.deviation(c, v), isNmc));
            }
            String head;
            if (!chem.mixed) {
                head = I18n.t("cells") + " " + first + "\u2013" + last
                        + (seen == 0 ? "" : " \u00b7 " + min + "\u2013" + max + " mV \u00b7 " + I18n.t("avg") + " " + Math.round((double) sum / seen));
            } else if (lSeen > 0 && nSeen > 0) {
                head = first + "\u2013" + last
                        + " \u00b7 " + I18n.t("LFP") + " " + lMin + "\u2013" + lMax
                        + " \u00b7 " + I18n.t("NCM") + " " + nMin + "\u2013" + nMax + " mV";
            } else if (lSeen > 0) {
                head = I18n.t("cells") + " " + first + "\u2013" + last + " \u00b7 " + I18n.t("LFP") + " "
                        + lMin + "\u2013" + lMax + " mV \u00b7 " + I18n.t("avg") + " " + Math.round((double) lSum / lSeen);
            } else if (nSeen > 0) {
                head = I18n.t("cells") + " " + first + "\u2013" + last + " \u00b7 " + I18n.t("NCM") + " "
                        + nMin + "\u2013" + nMax + " mV \u00b7 " + I18n.t("avg") + " " + Math.round((double) nSum / nSeen);
            } else {
                head = I18n.t("cells") + " " + first + "\u2013" + last;
            }
            modules.add(new Module(MODULE_NAMES[m], head, tiles));
        }
        DoubleMarks tempMarks = new DoubleMarks(exactTemps);
        List<Tile> sensors = new ArrayList<>();
        for (int s = 1; s <= sensorCount; s++) {
            Double dv = exactTemps.get(s);
            // the place names are those of the 12-sensor packs (EX5, Galaxy E5); other packs show the numbers only
            String name = VehicleProfile.hasEx5PackDrawing() && sensorCount == SENSORS ? " \u00b7 " + I18n.t(SENSOR_NAMES[s - 1]) : "";
            String text = dv == null ? UiFormat.MISSING
                    : fractionalTemps ? UiFormat.fixed(dv, 1, " \u00b0C") : StatusFormat.whole((int) Math.round(dv), " \u00b0C");
            sensors.add(new Tile("S" + s + name, text,
                    dv == null ? WAIT : tempBand((int) Math.round(dv)), tempMarks.of(dv)));
        }
        return new CellsModel(modules, sensors, chem.mixed, chem.maskLfpCount(), chem.maskNmcCount());
    }

    /** Out of the LFP cell bounds (below 2.8 V or above 3.65 V), as CELL_BAD in the WebView. */
    static boolean cellBad(double mv) {
        return VehicleProfile.hasLfpReference() && (mv < 2800 || mv > 3650);
    }

    /** Traffic light by distance from the pack median: 2 / 8 mV, or out of bounds. */
    static int cellBand(int mv, double median) {
        double d = Math.abs(mv - median);
        return cellBad(mv) || d > 8 ? DANGER : d > 2 ? WARN : GOOD;
    }

    /** Chemistry-aware traffic light: compares against the cell's own chemistry median and safety bounds. */
    static int cellBand(int cell, int mv, CellChemistry chem) {
        double d = Math.abs(chem.deviation(cell, mv));
        return chem.outOfBounds(cell, mv, VehicleProfile.hasLfpReference()) || d > 8 ? DANGER : d > 2 ? WARN : GOOD;
    }

    /** Sensor bands: warn from 35 °C, danger above 42 °C. */
    static int tempBand(int c) {
        return c > 42 ? DANGER : c >= 35 ? WARN : GOOD;
    }

    /** Valid cell voltages by cell number (1..the pack's cells, 2000-5000 mV). Not gated on the stream, like the WebView. */
    static Map<Integer, Integer> cellSamples(JSONObject data) { return cellSamples(data, SchematicData.cellCount(data)); }

    static Map<Integer, Integer> cellSamples(JSONObject data, int cellCount) {
        Map<Integer, Integer> out = new LinkedHashMap<>();
        JSONArray a = data == null ? null : data.optJSONArray("cells");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x == null) continue;
            Integer cell = whole(x.opt("cell")), mv = whole(x.opt("millivolts"));
            if (cell != null && cell >= 1 && cell <= cellCount && mv != null && mv >= 2000 && mv <= 5000) out.put(cell, mv);
        }
        return out;
    }

    /** The pack's temperature sensors (HvBattCellTNr, via the reader), else 12 on EX5, else actual temp array size. */
    static int sensorCount(JSONObject data) {
        int n = data == null ? 0 : data.optInt("expectedCellTempCount", 0);
        if (n >= 1 && n <= VehicleProfile.MAX_SENSORS) return n;
        if (VehicleProfile.hasEx5PackDrawing()) return SENSORS;
        JSONArray a = data == null ? null : data.optJSONArray("cellTemps");
        return a != null && a.length() >= 2 && a.length() <= VehicleProfile.MAX_SENSORS ? a.length() : 0;
    }

    /** Valid sensor temperatures by sensor number (1-12, -40..120 °C), only while the stream is up. */
    static Map<Integer, Integer> sensorTemps(JSONObject data) { return sensorTemps(data, sensorCount(data)); }

    static Map<Integer, Integer> sensorTemps(JSONObject data, int sensorCount) {
        Map<Integer, Integer> out = new LinkedHashMap<>();
        if (data == null || !data.optBoolean("streamConnected", false)) return out;
        JSONArray a = data.optJSONArray("cellTemps");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x == null) continue;
            Integer s = whole(x.opt("sensor")), t = whole(x.opt("tempC"));
            if (s != null && s >= 1 && s <= sensorCount && t != null && t >= -40 && t <= 120) out.put(s, t);
        }
        return out;
    }

    /** Valid sensor temperatures preserving DoIP 4B2C 0.01 °C fractional precision (falls back to integer APVP values). */
    static Map<Integer, Double> sensorTempsExact(JSONObject data) { return sensorTempsExact(data, sensorCount(data)); }

    static Map<Integer, Double> sensorTempsExact(JSONObject data, int sensorCount) {
        Map<Integer, Double> out = new LinkedHashMap<>();
        if (data == null || !data.optBoolean("streamConnected", false)) return out;
        JSONArray a = data.optJSONArray("cellTemps");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x == null) continue;
            Integer s = whole(x.opt("sensor"));
            Object tv = x.opt("tempC");
            if (s == null || s < 1 || s > sensorCount || !(tv instanceof Number)) continue;
            double d = ((Number) tv).doubleValue();
            if (Double.isFinite(d) && d >= -40 && d <= 120) out.put(s, d);
        }
        return out;
    }

    /** An integral JSON number, else null (Number.isInteger in the WebView). */
    static Integer whole(Object v) {
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        if (Double.isNaN(d) || d != Math.rint(d) || Math.abs(d) > Integer.MAX_VALUE) return null;
        return (int) d;
    }

    /** ▼ / ▲ on the first lowest / highest value in drawing order, only when the set has a spread. */
    private static final class Marks {
        private final Integer lo, hi;
        private boolean doneLo, doneHi;

        Marks(Map<Integer, Integer> values) {
            Integer l = null, h = null;
            for (Integer v : values.values()) {
                if (l == null || v < l) l = v;
                if (h == null || v > h) h = v;
            }
            boolean spread = l != null && h > l;
            lo = spread ? l : null;
            hi = spread ? h : null;
        }

        String of(Integer v) {
            if (v == null || lo == null) return "";
            if (v.equals(lo) && !doneLo) { doneLo = true; return "\u25bc"; }
            if (v.equals(hi) && !doneHi) { doneHi = true; return "\u25b2"; }
            return "";
        }
    }

    private static final class DoubleMarks {
        private final Double lo, hi;
        private boolean doneLo, doneHi;

        DoubleMarks(Map<Integer, Double> values) {
            Double l = null, h = null;
            for (Double v : values.values()) {
                if (l == null || v < l) l = v;
                if (h == null || v > h) h = v;
            }
            boolean spread = l != null && h - l > 1e-6;
            lo = spread ? l : null;
            hi = spread ? h : null;
        }

        String of(Double v) {
            if (v == null || lo == null) return "";
            if (Math.abs(v - lo) < 1e-6 && !doneLo) { doneLo = true; return "\u25bc"; }
            if (Math.abs(v - hi) < 1e-6 && !doneHi) { doneHi = true; return "\u25b2"; }
            return "";
        }
    }
}
