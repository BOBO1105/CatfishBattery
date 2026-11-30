package com.catfish.battery;

import java.util.Locale;

/**
 * Which car and which battery pack the app runs on. Both are detected automatically (the driver can pin either one in
 * Settings > Vehicle when detection is wrong or not yet possible); add a model or pack here to support another car.
 *
 * Model: Build.MODEL first, then the VHAL INFO_MODEL. The Galaxy E5 and the overseas EX5 share the e245 platform and
 * Build.PRODUCT (antora1000_e245); only the model tells them apart: "E245" (INFO_MODEL 999722) is the Galaxy E5,
 * "Geely EX5" the EX5. "E245-A1" and other suffixed builds are not the Galaxy E5 and stay generic.
 *
 * Pack: the BMS cell struct (PA_HvBattCellUIInfo_Res) carries the number of frames (cells + 3) in every record and the
 * cell count itself in frame 0, so the pack is known from the first struct; HvBattCap (Ah) and the temperature sensor
 * count (HvBattCellTNr) only confirm it. Specs from the EVCC fleet logs (2026-09..11, read only): Galaxy E5 116 cells
 * 133.5 Ah, 118 cells 162.5 Ah, 134 cells 162.5 Ah, 12 sensors each; EX5 118 / 162.5 / 12; EX5 EM-i 112 / 52.5 / 8.
 */
final class VehicleProfile {
    enum Model {
        GALAXY_E5("银河 E5", "Galaxy E5", "E245"),
        EX5("吉利 EX5", "Geely EX5", "E245"),
        EX5_EMI("吉利 EX5 EM-i", "Geely EX5 EM-i", "P145"),
        EX2("吉利 EX2", "Geely EX2", "E22"),
        GENERIC("吉利车型", "Geely", "");

        final String zh, en, code;

        Model(String zh, String en, String code) { this.zh = zh; this.en = en; this.code = code; }

        String title() { return I18n.zh() ? zh : en; }
    }

    /** One battery pack. Module split P1 P2 P3 P4 follows {@link #modules(int)}; usable Wh per SOC % drives charge estimates. */
    enum Pack {
        // Galaxy E5: three ranges (CLTC), named by the owner; the 610 km pack's kWh is scaled from the 118-cell pack
        E5_440(Model.GALAXY_E5, 116, 133.5, 12, 49.52, false, "440 km"),
        E5_530(Model.GALAXY_E5, 118, 162.5, 12, 60.22, false, "530 km"),
        E5_610(Model.GALAXY_E5, 134, 162.5, 12, 68.39, true, "610 km"),
        EX5_60(Model.EX5, 118, 162.5, 12, 60.22, false, "60.22 kWh"),
        EMI_18(Model.EX5_EMI, 112, 52.5, 8, 18.4, false, "18.4 kWh");

        final Model model;
        final int cells, sensors;
        final double ah, kwh;
        /** kWh is derived (cell count x the 118-cell pack's energy per cell), not a published figure. */
        final boolean kwhEstimated;
        final String version;

        Pack(Model model, int cells, double ah, int sensors, double kwh, boolean kwhEstimated, String version) {
            this.model = model; this.cells = cells; this.ah = ah; this.sensors = sensors;
            this.kwh = kwh; this.kwhEstimated = kwhEstimated; this.version = version;
        }

        /** Usable energy per SOC %: 550 Wh measured on the 60.22 kWh EX5 pack (91.3 %), the same share for the others. */
        double whPerSoc() { return kwh * 1000 * USABLE / 100; }

        /** "530 km · 118 串 · 162.5 Ah" */
        String summary() {
            return version + " · " + cells + (I18n.zh() ? " 串" : " cells") + " · " + UiFormat.fixed(ah, 1, " Ah");
        }

        String id() { return name(); }
    }

    static final double USABLE = 550d / 602.2d;
    static final int MAX_CELLS = 200, MAX_SENSORS = 24;

    private static volatile Model model = Model.GENERIC;
    private static volatile Pack pack;
    private static volatile Model manualModel;
    private static volatile Pack manualPack;
    private static volatile int seenCells, seenSensors;
    private static volatile double seenAh = Double.NaN;

    private VehicleProfile() { }

    /** Model from Build.MODEL / Build.PRODUCT, else the VHAL INFO_MODEL string; GENERIC when nothing matches. */
    static Model detectModel(String buildModel, String buildProduct, String vhalInfoModel) {
        String m = norm(buildModel), info = norm(vhalInfoModel);
        if (m.equals("e245") || info.equals("999722")) return Model.GALAXY_E5;
        if (m.contains("ex5 em-i") || m.contains("ex5 emi") || info.contains("ex5 em-i")) return Model.EX5_EMI;
        if (m.contains("ex5") || info.contains("ex5")) return Model.EX5;
        if (m.contains("ex2") || info.contains("ex2")) return Model.EX2;
        if (m.startsWith("e245")) return Model.GENERIC; // E245-A1, E06_E245-A2-LITE: other cars on this platform
        VehiclePlatform p = VehiclePlatform.of(buildProduct);
        if (p == VehiclePlatform.EX5_EMI) return Model.EX5_EMI;
        if (p == VehiclePlatform.EX2) return Model.EX2;
        return Model.GENERIC;
    }

    /** The pack with this cell count (and capacity when known) for the model, else for any model; null when none. */
    static Pack detectPack(Model model, int cells, double ah) {
        if (cells <= 0) return null;
        Pack any = null;
        for (Pack p : Pack.values()) {
            if (p.cells != cells || (Double.isFinite(ah) && ah > 0 && Math.abs(p.ah - ah) > 1)) continue;
            if (p.model == model) return p;
            if (any == null) any = p;
        }
        return any;
    }

    /** P1 P2 P3 P4 cell counts: the larger halves first, so 118 = 30 30 29 29 (the EX5 drawing) and 134 = 34 34 33 33. */
    static int[] modules(int cells) {
        int base = cells / 4, extra = cells % 4;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) out[i] = base + (i < extra ? 1 : 0);
        return out;
    }

    /** First cell of each module P1..P4 in cell-number order. */
    static int[] moduleStarts(int cells) {
        int[] sizes = modules(cells), starts = new int[4];
        for (int i = 0, at = 1; i < 4; at += sizes[i++]) starts[i] = at;
        return starts;
    }

    // ---- live state ----

    static final String KEY_MODEL = "vehicleModel", KEY_PACK = "vehiclePack", AUTO = "auto";

    /** Detects the model from this build and applies the driver's pinned model / pack (Settings > Vehicle). */
    static void init(android.content.Context context) {
        setDetectedModel(detectModel(android.os.Build.MODEL, android.os.Build.PRODUCT, null));
        if (model == Model.GALAXY_E5) BatterySettings.defaultCurrency = "CNY"; // a China-market car
        android.content.SharedPreferences p = context.getApplicationContext()
                .getSharedPreferences(I18n.PREFS, android.content.Context.MODE_PRIVATE);
        setManual(modelOf(p.getString(KEY_MODEL, AUTO)), packOf(p.getString(KEY_PACK, AUTO)));
    }

    static void save(android.content.Context context, String modelName, String packName) {
        context.getApplicationContext().getSharedPreferences(I18n.PREFS, android.content.Context.MODE_PRIVATE).edit()
                .putString(KEY_MODEL, modelOf(modelName) == null ? AUTO : modelName)
                .putString(KEY_PACK, packOf(packName) == null ? AUTO : packName).apply();
        setManual(modelOf(modelName), packOf(packName));
    }

    static Model modelOf(String name) {
        for (Model m : Model.values()) if (m.name().equals(name)) return m;
        return null;
    }

    static Pack packOf(String name) {
        for (Pack p : Pack.values()) if (p.name().equals(name)) return p;
        return null;
    }

    static Model detectedModel() { return model; }

    /** The pack detection alone, ignoring a pinned pack (Settings shows both). */
    static Pack detectedPack() { return pack; }

    static void setDetectedModel(Model m) { model = m == null ? Model.GENERIC : m; refreshPack(); }

    static void setManual(Model m, Pack p) { manualModel = m; manualPack = p; }

    /** From the cell struct; the first full frame count wins until the APVP stream reconnects. */
    static void observeCells(int cells) {
        if (cells > 0 && cells <= MAX_CELLS) seenCells = cells;
        refreshPack();
    }

    static void observeCapacity(double ah) {
        if (Double.isFinite(ah) && ah > 0) seenAh = ah;
        refreshPack();
    }

    static void observeSensors(int sensors) {
        if (sensors > 0 && sensors <= MAX_SENSORS) seenSensors = sensors;
    }

    private static void refreshPack() {
        Pack p = detectPack(model(), seenCells, seenAh);
        // EX5 EM-i builds report themselves as "Geely EX5": the 112-cell 52.5 Ah pack tells them apart
        if (p != null && p.model == Model.EX5_EMI && model == Model.EX5) model = Model.EX5_EMI;
        pack = p;
    }

    static Model model() {
        Model m = manualModel;
        return m != null ? m : model;
    }

    static boolean modelManual() { return manualModel != null; }

    static boolean packManual() { return manualPack != null; }

    /** The pinned pack, else the detected one; null while unknown (no struct seen yet on an unknown pack). */
    static Pack pack() {
        Pack p = manualPack;
        return p != null ? p : pack;
    }

    /** Cells to draw: the pack's, else the count the BMS reported, else the EX5 drawing's 118. */
    static int cellCount() {
        Pack p = pack();
        if (p != null) return p.cells;
        int seen = seenCells;
        return seen > 0 ? seen : 118;
    }

    /** Temperature sensors: the pack's, else HvBattCellTNr, else 12. The schematic has 12 anchors. */
    static int sensorCount() {
        Pack p = pack();
        if (p != null) return p.sensors;
        int seen = seenSensors;
        return seen > 0 ? seen : 12;
    }

    static int seenCells() { return seenCells; }

    /** Usable Wh per SOC %, for charges logged without the car's own pack energy. */
    static double whPerSoc() {
        Pack p = pack();
        return p != null ? p.whPerSoc() : 550d;
    }

    /** "银河 E5" / "Galaxy E5 · 530 km" for the header. */
    static String title() {
        Pack p = pack();
        return model().title() + (p != null && p.model == model() ? " · " + p.version : "");
    }

    /** JSON for the pages: {"model":..,"modelName":..,"pack":..,"cells":..,"sensors":..,"auto":..}. */
    static String json() {
        Pack p = pack();
        return "{\"model\":\"" + model().name() + "\",\"modelName\":\"" + model().title() + "\",\"pack\":"
                + (p == null ? "null" : "\"" + p.name() + "\"") + ",\"packSummary\":\""
                + (p == null ? "" : p.summary()) + "\",\"cells\":" + cellCount() + ",\"sensors\":" + sensorCount()
                + ",\"seenCells\":" + seenCells + ",\"modelAuto\":" + !modelManual() + ",\"packAuto\":" + !packManual() + "}";
    }

    /** Test hook: forget everything observed and pinned. */
    static void reset() {
        model = Model.GENERIC; pack = null; manualModel = null; manualPack = null;
        seenCells = 0; seenSensors = 0; seenAh = Double.NaN;
    }

    private static String norm(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }
}
