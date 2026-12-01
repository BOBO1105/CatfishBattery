package com.catfish.battery;

import java.util.Locale;

/**
 * Which car and which battery pack the app runs on.
 *
 * Model: Build.MODEL first, then the VHAL INFO_MODEL; the driver can pin it in Settings > Vehicle. The Galaxy E5 and
 * the overseas EX5 share the e245 platform and Build.PRODUCT (antora1000_e245); only the model tells them apart: "E245"
 * (INFO_MODEL 999722) is the Galaxy E5, "Geely EX5" the EX5. "E245-A1" and other suffixed builds stay generic.
 *
 * Pack: read live, never chosen. The BMS cell struct (PA_HvBattCellUIInfo_Res) carries the cell count in frame 0,
 * HvBattCap the capacity (Ah) and the temperature multiplex the sensor numbers, so any pack on any model adapts by
 * itself; the energy is cells x Ah x 3.2 V (LFP nominal). {@link Pack} only names packs already seen in the EVCC fleet
 * logs (2026-09..11, read only) and carries their published kWh. No property reports the rated range (440 / 530 /
 * 610 km) or, on the Galaxy E5, the energy left (HvBattEgyAvlDcha1 and EV_BATTERY_LEVEL stay 0 there; on the EX5
 * both report it), so that range name comes from this table and the energy left is estimated from the SOC.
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

    /** A pack seen in the fleet logs: its name and published energy (NaN: none published, computed instead). */
    enum Pack {
        E5_440(Model.GALAXY_E5, 116, 133.5, 12, 49.52, "440 km"),
        E5_530(Model.GALAXY_E5, 118, 162.5, 12, 60.22, "530 km"),
        E5_610(Model.GALAXY_E5, 134, 162.5, 12, Double.NaN, "610 km"),
        EX5_60(Model.EX5, 118, 162.5, 12, 60.22, "60.22 kWh"),
        EMI_18(Model.EX5_EMI, 112, 52.5, 8, 18.4, "18.4 kWh");

        final Model model;
        final int cells, sensors;
        final double ah, kwh;
        final String version;

        Pack(Model model, int cells, double ah, int sensors, double kwh, String version) {
            this.model = model; this.cells = cells; this.ah = ah; this.sensors = sensors;
            this.kwh = kwh; this.version = version;
        }
    }

    /** Usable share of the nominal energy: 550 Wh per SOC % measured on the 60.22 kWh EX5 pack (91.3 %). */
    static final double USABLE = 550d / 602.2d;
    /** Nominal LFP cell voltage, for packs without a published energy. */
    static final double CELL_V = 3.2;
    static final int MAX_CELLS = 200, MAX_SENSORS = 24;

    private static volatile Model model = Model.GENERIC;
    private static volatile Pack pack;
    private static volatile Model manualModel;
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

    /** The known pack with this cell count (and capacity when known) for the model, else for any model; null when none. */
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

    /** Nominal kWh: cells x Ah x 3.2 V; NaN unless both are known. */
    static double nominalKwh(int cells, double ah) {
        return cells > 0 && Double.isFinite(ah) && ah > 0 ? cells * ah * CELL_V / 1000 : Double.NaN;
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

    static final String KEY_MODEL = "vehicleModel", AUTO = "auto";

    /** Detects the model from this build and applies the driver's pinned model (Settings > Vehicle). */
    static void init(android.content.Context context) {
        setDetectedModel(detectModel(android.os.Build.MODEL, android.os.Build.PRODUCT, null));
        if (model == Model.GALAXY_E5) BatterySettings.defaultCurrency = "CNY"; // a China-market car
        android.content.SharedPreferences p = context.getApplicationContext()
                .getSharedPreferences(I18n.PREFS, android.content.Context.MODE_PRIVATE);
        setManual(modelOf(p.getString(KEY_MODEL, AUTO)));
    }

    static void save(android.content.Context context, String modelName) {
        context.getApplicationContext().getSharedPreferences(I18n.PREFS, android.content.Context.MODE_PRIVATE).edit()
                .putString(KEY_MODEL, modelOf(modelName) == null ? AUTO : modelName).apply();
        setManual(modelOf(modelName));
    }

    static Model modelOf(String name) {
        for (Model m : Model.values()) if (m.name().equals(name)) return m;
        return null;
    }

    static Model detectedModel() { return model; }

    static void setDetectedModel(Model m) { model = m == null ? Model.GENERIC : m; refreshPack(); }

    static void setManual(Model m) { manualModel = m; refreshPack(); }

    /** Frame 0 of the cell struct; the latest count wins (a reconnect re-reads it). */
    static void observeCells(int cells) {
        if (cells > 0 && cells <= MAX_CELLS) seenCells = cells;
        refreshPack();
    }

    /** HvBattCap (Ah). */
    static void observeCapacity(double ah) {
        if (Double.isFinite(ah) && ah > 0) seenAh = ah;
        refreshPack();
    }

    /** The highest temperature sensor number seen on the multiplex. */
    static void observeSensor(int number) {
        if (number > seenSensors && number <= MAX_SENSORS) seenSensors = number;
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

    /** The known pack matching what the BMS reports; null for a pack not in the table or before the first struct. */
    static Pack pack() { return pack; }

    /** Cells to draw: the count the BMS reported, else 118 (the EX5 drawing) until the first struct. */
    static int cellCount() {
        int seen = seenCells;
        return seen > 0 ? seen : 118;
    }

    static int seenCells() { return seenCells; }

    /** HvBattCap in Ah; NaN until reported. */
    static double capacityAh() { return seenAh; }

    /** Temperature sensors: the known pack's, else the highest number seen, else 12 (the schematic's anchors). */
    static int sensorCount() {
        int seen = seenSensors;
        Pack p = pack;
        if (p != null) return Math.max(p.sensors, seen); // the multiplex fills in over a few seconds
        return seen > 0 ? seen : 12;
    }

    /** Nominal kWh: the known pack's published figure, else cells x Ah x 3.2 V; NaN until both are reported. */
    static double energyKwh() {
        Pack p = pack;
        if (p != null && Double.isFinite(p.kwh)) return p.kwh;
        return nominalKwh(seenCells, seenAh);
    }

    /** True when {@link #energyKwh()} is a published figure rather than cells x Ah x 3.2 V. */
    static boolean energyPublished() {
        Pack p = pack;
        return p != null && Double.isFinite(p.kwh);
    }

    /** Usable Wh per SOC %, for the energy left and charges logged without the car's own pack energy. */
    static double whPerSoc() {
        double kwh = energyKwh();
        return Double.isFinite(kwh) ? kwh * 1000 * USABLE / 100 : 550d;
    }

    /** "116 串 · 133.5 Ah · 49.5 kWh" from what the BMS reported; "" before the first struct. */
    static String packSummary() {
        int cells = seenCells;
        if (cells <= 0) return "";
        double ah = seenAh, kwh = energyKwh();
        return cells + (I18n.zh() ? " 串" : " cells") + (Double.isFinite(ah) ? " · " + UiFormat.fixed(ah, 1, " Ah") : "")
                + (Double.isFinite(kwh) ? " · " + UiFormat.fixed(kwh, 1, " kWh") : "");
    }

    /** "银河 E5 · 440 km" for a known pack, "银河 E5 · 49.5 kWh" for another one, "银河 E5" before the BMS reports. */
    static String title() {
        Pack p = pack;
        if (p != null && p.model == model()) return model().title() + " · " + p.version;
        double kwh = energyKwh();
        return model().title() + (Double.isFinite(kwh) ? " · " + UiFormat.fixed(kwh, 1, " kWh") : "");
    }

    /** JSON for the pages. */
    static String json() {
        Pack p = pack;
        double kwh = energyKwh(), ah = seenAh;
        return "{\"model\":\"" + model().name() + "\",\"modelName\":\"" + model().title() + "\",\"pack\":"
                + (p == null ? "null" : "\"" + p.name() + "\"") + ",\"packVersion\":\"" + (p == null ? "" : p.version)
                + "\",\"packSummary\":\"" + packSummary() + "\",\"cells\":" + cellCount() + ",\"sensors\":" + sensorCount()
                + ",\"seenCells\":" + seenCells + ",\"ah\":" + (Double.isFinite(ah) ? ah : "null")
                + ",\"kwh\":" + (Double.isFinite(kwh) ? Math.round(kwh * 100) / 100d : "null")
                + ",\"kwhPublished\":" + energyPublished() + ",\"modelAuto\":" + !modelManual() + "}";
    }

    /** Test hook: forget everything observed and pinned. */
    static void reset() {
        model = Model.GENERIC; pack = null; manualModel = null;
        seenCells = 0; seenSensors = 0; seenAh = Double.NaN;
    }

    private static String norm(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }
}
