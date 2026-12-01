package com.catfish.battery;

import java.util.Locale;

/**
 * Which car and which battery pack the app runs on.
 *
 * Model: Build.MODEL first, then the VHAL INFO_MODEL; the driver can pin it in Settings > Vehicle. The Galaxy E5 and
 * the overseas EX5 share the e245 platform and Build.PRODUCT (antora1000_e245); only the model tells them apart: "E245"
 * (INFO_MODEL 999722) is the Galaxy E5, "Geely EX5" the EX5. "E245-A1" and other suffixed builds stay generic.
 *
 * Pack: everything is read from the car, nothing is looked up. Cells: frame 0 of the BMS cell struct
 * (PA_HvBattCellUIInfo_Res). Capacity: HvBattCap (Ah). Temperature sensors: HvBattCellTNr. Rated range:
 * DstEstimdToEmptyForTarSoc1 while the range display is set to rated (ShowTypOfDTESet = 1), kept once seen.
 * Nominal energy: cells x Ah x 3.2 V (LFP nominal; 116 x 133.5 Ah gives 49.55 kWh against the 49.52 published for the
 * 440 km Galaxy E5); shown as "nominal" only. The energy the app works with is the BMS's own usable window
 * (HvBattEgyAvlDcha1 + HvBattEgyAvlChrg1 from CAN, see PackEnergy), kept in prefs so it is known before the first read.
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

    /** Nominal LFP cell voltage. */
    static final double CELL_V = 3.2;
    static final int MAX_CELLS = 200, MAX_SENSORS = 24;
    /** ShowTypOfDTESet: 1 = rated (NormalType), 2 = dynamic. */
    static final int RANGE_RATED = 1, RANGE_DYNAMIC = 2;

    private static volatile Model model = Model.GENERIC;
    private static volatile Model manualModel;
    private static volatile int seenCells, seenSensors, maxSensor, ratedKm, usableWh;
    private static volatile double seenAh = Double.NaN;
    private static volatile android.content.SharedPreferences store;

    private VehicleProfile() { }

    /** Model from Build.MODEL / Build.PRODUCT, else the VHAL INFO_MODEL string; GENERIC when nothing matches. */
    static Model detectModel(String buildModel, String buildProduct, String vhalInfoModel) {
        String m = norm(buildModel), info = norm(vhalInfoModel);
        if (m.equals("e245") || info.equals("999722")) return Model.GALAXY_E5;
        // EX5 EM-i builds call themselves "Geely EX5": their p145 platform tells them apart
        if (VehiclePlatform.of(buildProduct) == VehiclePlatform.EX5_EMI) return Model.EX5_EMI;
        if (m.contains("ex5 em-i") || m.contains("ex5 emi") || info.contains("ex5 em-i")) return Model.EX5_EMI;
        if (m.contains("ex5") || info.contains("ex5")) return Model.EX5;
        if (m.contains("ex2") || info.contains("ex2")) return Model.EX2;
        if (m.startsWith("e245")) return Model.GENERIC; // E245-A1, E06_E245-A2-LITE: other cars on this platform
        VehiclePlatform p = VehiclePlatform.of(buildProduct);
        if (p == VehiclePlatform.EX5_EMI) return Model.EX5_EMI;
        if (p == VehiclePlatform.EX2) return Model.EX2;
        return Model.GENERIC;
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

    static final String KEY_MODEL = "vehicleModel", KEY_RATED = "ratedRangeKm", KEY_USABLE = "usableWh", AUTO = "auto";

    /** Detects the model, applies the driver's pinned model and restores the rated range seen before. */
    static void init(android.content.Context context) {
        store = context.getApplicationContext().getSharedPreferences(I18n.PREFS, android.content.Context.MODE_PRIVATE);
        setDetectedModel(detectModel(android.os.Build.MODEL, android.os.Build.PRODUCT, null));
        if (model == Model.GALAXY_E5) BatterySettings.defaultCurrency = "CNY"; // a China-market car
        android.content.SharedPreferences p = store;
        setManual(modelOf(p.getString(KEY_MODEL, AUTO)));
        ratedKm = p.getInt(KEY_RATED, 0);
        usableWh = p.getInt(KEY_USABLE, 0);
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

    static void setDetectedModel(Model m) { model = m == null ? Model.GENERIC : m; }

    static void setManual(Model m) { manualModel = m; }

    /** Frame 0 of the cell struct; the latest count wins (a reconnect re-reads it). */
    static void observeCells(int cells) {
        if (cells > 0 && cells <= MAX_CELLS) seenCells = cells;
    }

    /** HvBattCap (Ah). */
    static void observeCapacity(double ah) {
        if (Double.isFinite(ah) && ah > 0) seenAh = ah;
    }

    /** HvBattCellTNr: the number of temperature sensors. */
    static void observeSensorCount(int count) {
        if (count > 0 && count <= MAX_SENSORS) seenSensors = count;
    }

    /** A sensor number on the temperature multiplex, for cars without HvBattCellTNr. */
    static void observeSensorNumber(int number) {
        if (number > maxSensor && number <= MAX_SENSORS) maxSensor = number;
    }

    /**
     * The full-charge range (DstEstimdToEmptyForTarSoc1) under the range display mode (ShowTypOfDTESet): in rated mode
     * it is the rated range (440 / 530 / 610 km on the Galaxy E5), kept so it is known in dynamic mode too.
     */
    static void observeFullRange(int mode, double km) {
        if (mode != RANGE_RATED || !Double.isFinite(km) || km < 50 || km > 2000) return;
        int rounded = (int) Math.round(km);
        if (rounded == ratedKm) return;
        ratedKm = rounded;
        android.content.SharedPreferences p = store;
        if (p != null) p.edit().putInt(KEY_RATED, rounded).apply();
    }

    /**
     * The BMS's usable window (HvBattEgyAvlDcha1 + HvBattEgyAvlChrg1, Wh). Saved when it moves by 100 Wh or more, so a
     * restart has it before the first CAN read without writing prefs every 30 s.
     */
    static void observeUsableEnergy(double wh) {
        if (!Double.isFinite(wh) || wh < 1000 || wh > 300_000) return;
        int rounded = (int) Math.round(wh), before = usableWh;
        usableWh = rounded;
        android.content.SharedPreferences p = store;
        if (p != null && Math.abs(rounded - before) >= 100) p.edit().putInt(KEY_USABLE, rounded).apply();
    }

    /** The BMS's usable window in Wh (live, else the last one seen); 0 until the first CAN read. */
    static int usableWh() { return usableWh; }

    static Model model() {
        Model m = manualModel;
        return m != null ? m : model;
    }

    static boolean modelManual() { return manualModel != null; }

    /**
     * Whether the BECM's SOH (UDS DID 496D through Dxapp's VehicleDiagIF) can be read. Not on the Galaxy E5: its
     * firmware has no com.geely.udsmiddleware.VehicleDiagIF (ClassNotFoundException on the car, 2026-12-01), so its SOH
     * comes from the BMS over CAN (HvBattEgyCdn, canspi) alone.
     */
    static boolean becmSohReadable() { return model() != Model.GALAXY_E5; }

    /** Cells to draw: the count the BMS reported, else 118 (the EX5 drawing) until the first struct. */
    static int cellCount() {
        int seen = seenCells;
        return seen > 0 ? seen : 118;
    }

    static int seenCells() { return seenCells; }

    /** HvBattCap in Ah; NaN until reported. */
    static double capacityAh() { return seenAh; }

    /** Temperature sensors: HvBattCellTNr, else the highest number seen, else 12 (the schematic's anchors). */
    static int sensorCount() {
        if (seenSensors > 0) return seenSensors;
        return maxSensor > 0 ? maxSensor : 12;
    }

    /** The rated range seen in rated display mode, 0 until then. */
    static int ratedRangeKm() { return ratedKm; }

    /** Nominal kWh from the BMS: cells x Ah x 3.2 V; NaN until both are reported. */
    static double energyKwh() { return nominalKwh(seenCells, seenAh); }

    /** Usable Wh per SOC %: the BMS window / 100, for charges logged without the car's energy; NaN until known. */
    static double whPerSoc() {
        int wh = usableWh;
        return wh > 0 ? wh / 100d : Double.NaN;
    }

    /** "116 串 · 133.5 Ah · 标称 49.6 kWh" from what the BMS reported; "" before the first struct. */
    static String packSummary() {
        int cells = seenCells;
        if (cells <= 0) return "";
        double ah = seenAh, kwh = energyKwh();
        return cells + (I18n.zh() ? " 串" : " cells") + (Double.isFinite(ah) ? " · " + UiFormat.fixed(ah, 1, " Ah") : "")
                + (Double.isFinite(kwh) ? " · " + I18n.t("nominal") + " " + UiFormat.fixed(kwh, 1, " kWh") : "");
    }

    /** "银河 E5 · 440 km" once the rated range is known, "银河 E5 · 49.6 kWh" before, "银河 E5" before the BMS reports. */
    static String title() {
        if (ratedKm > 0) return model().title() + " · " + ratedKm + " km";
        double kwh = energyKwh();
        return model().title() + (Double.isFinite(kwh) ? " · " + UiFormat.fixed(kwh, 1, " kWh") : "");
    }

    /** JSON for the pages. */
    static String json() {
        double kwh = energyKwh(), ah = seenAh;
        return "{\"model\":\"" + model().name() + "\",\"modelName\":\"" + model().title()
                + "\",\"packSummary\":\"" + packSummary() + "\",\"cells\":" + cellCount() + ",\"sensors\":" + sensorCount()
                + ",\"seenCells\":" + seenCells + ",\"ah\":" + (Double.isFinite(ah) ? ah : "null")
                + ",\"kwh\":" + (Double.isFinite(kwh) ? Math.round(kwh * 100) / 100d : "null")
                + ",\"ratedKm\":" + (ratedKm > 0 ? ratedKm : "null") + ",\"usableWh\":" + (usableWh > 0 ? usableWh : "null")
                + ",\"modelAuto\":" + !modelManual() + "}";
    }

    /** Test hook: forget everything observed and pinned. */
    static void reset() {
        model = Model.GENERIC; manualModel = null; store = null;
        seenCells = 0; seenSensors = 0; maxSensor = 0; ratedKm = 0; usableWh = 0; seenAh = Double.NaN;
    }

    private static String norm(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }
}
