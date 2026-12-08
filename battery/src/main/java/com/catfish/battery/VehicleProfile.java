package com.catfish.battery;

import java.util.Locale;

/**
 * Which car and which battery pack the app runs on.
 *
 * Model: Build.MODEL first, then the VHAL INFO_MODEL; the driver can pin it in Settings > Vehicle. The Galaxy E5 and
 * the overseas EX5 share the e245 platform and Build.PRODUCT (antora1000_e245); only the model tells them apart: "E245"
 * is the Galaxy E5, "Geely EX5" the EX5. "E245-A1" and other suffixed builds stay generic.
 *
 * Pack: everything is read from the car, nothing is looked up. Cells: frame 0 of the BMS cell struct
 * (PA_HvBattCellUIInfo_Res). Capacity: HvBattCap (Ah). Temperature sensors: HvBattCellTNr. Rated range: the car has no
 * signal for it (DstEstimdToEmptyForTarSoc1 read 395 km in rated mode on a 440 km E245: the range at the charge
 * target), so it is estimated from the car's rated remaining range across SOC ({@link RatedRangeEstimate}).
 * Nominal energy: cells x Ah x 3.2 V (LFP nominal; 116 x 133.5 Ah gives 49.55 kWh against the 49.52 published for the
 * 440 km Galaxy E5); shown as "nominal" only. The energy the app works with is the BMS's own usable window
 * (HvBattEgyAvlDcha1 + HvBattEgyAvlChrg1 from CAN, see PackEnergy), kept in prefs so it is known before the first read.
 */
final class VehicleProfile {
    enum Model {
        GALAXY_E5("银河 E5", "Galaxy E5", "E245"),
        EX5("吉利 EX5", "Geely EX5", "E245"),
        EX5_EMI("吉利 EX5 EM-i", "Geely EX5 EM-i", "P145"),
        // 2026 Galaxy Starship 7 EM-i (China; the EX5 EM-i abroad): a plug-in hybrid on the E245 data paths
        STARSHIP_7("银河星舰 7", "Galaxy Starship 7", "P145"),
        STARSHIP_7_2025("银河星舰 7（25 款）", "Galaxy Starship 7 (2025)", "P145"),
        GALAXY_L6_EMI("银河 L6 EM-i", "Galaxy L6 EM-i", "FS12-A1"),
        EX2("吉利 EX2", "Geely EX2", "E22"),
        // Geely Geome Xingyuan (China; Android 9 ECARX E02, Build.MODEL E22H / Build.PRODUCT IHU801G): EVCC CAPI route
        XINGYUAN("银河星愿", "Geome Xingyuan", "E22H"),
        LYNK_08("领克 08", "Lynk & Co 08", "DX11"),
        // 2026 Lynk & Co 08 EM-P (DX11-A1, GEEA 3.0): an E245-family data car, not the 2023 DX11's protocol
        LYNK_08_2026("领克 08（26 款）", "Lynk & Co 08 (2026)", "DX11-A1"),
        // Lynk & Co 07 EM-P (se1000_ds11_slave) and Galaxy Xingyao 8 (se1000_p171_slave): SiEngine SE1000 PHEVs.
        LYNK_07("领克 07", "Lynk & Co 07", "DS11"),
        GALAXY_XINGYAO_8("银河星耀 8", "Galaxy Xingyao 8", "P171"),
        // Lynk & Co Z20 (pure EV, se1000_e335_slave): SiEngine VHAL ids matching DX11, but a BEV with no hybrid signals.
        LYNK_Z20("领克 Z20", "Lynk & Co Z20", "E335"),
        // Lynk & Co 10 EV (pure 800 V EV, E371-A2 / DHU067L): E245-family route with 800 V / 900 V and GB/T 32960 signals.
        LYNK_10_EV("领克 10 EV", "Lynk & Co 10 EV", "E371-A2"),
        GENERIC("--", "--", "");

        final String zh, en, code;

        Model(String zh, String en, String code) { this.zh = zh; this.en = en; this.code = code; }

        String title() { return displayTitle(this, android.os.Build.MODEL, android.os.Build.PRODUCT, I18n.zh()); }
    }

    /** Nominal LFP cell voltage. */
    static final double CELL_V = 3.2;
    static final int MAX_CELLS = 260, MAX_SENSORS = 48;
    /** ShowTypOfDTESet: 1 = rated (NormalType), 2 = dynamic. */
    static final int RANGE_RATED = 1, RANGE_DYNAMIC = 2;

    private static volatile Model model = Model.GENERIC;
    private static volatile Model manualModel;
    private static volatile int seenCells, seenSensors, maxSensor, usableWh;
    private static volatile double seenAh = Double.NaN, reportedWh = Double.NaN;
    private static volatile android.content.SharedPreferences store;

    private VehicleProfile() { }

    static final class Identification {
        final Model model;
        final String source;
        final boolean familyNameOnly;

        Identification(Model model, String source) {
            this(model, source, false);
        }

        Identification(Model model, String source, boolean familyNameOnly) {
            this.model = model;
            this.source = source;
            this.familyNameOnly = familyNameOnly;
        }
    }

    private static final Identification UNKNOWN = new Identification(Model.GENERIC, "");
    private static volatile String modelSource = "";
    private static volatile boolean otherDx11Generation, familyNameOnly;

    static Model detectModel(String buildModel, String buildProduct, String vhalInfoModel) {
        return identify(buildModel, buildProduct, vhalInfoModel).model;
    }

    /** Use an identifying build before the optional global INFO_MODEL. Some vehicles share the same VHAL string. */
    static Identification identify(String buildModel, String buildProduct, String vhalInfoModel) {
        String m = norm(buildModel), info = norm(vhalInfoModel);
        VehiclePlatform platform = VehiclePlatform.of(buildProduct);
        // Diagnostic export 2026-12-06: Build.MODEL E371-A2, PRODUCT DHU067L, INFO_MODEL 999722 (shared with E245/DX11-A1).
        // Match the exact E371-A2 build only; other E371 variants and bare DHU067L stay generic until checked.
        if (m.equals(LYNK_10_EV_BUILD)) return new Identification(Model.LYNK_10_EV, "Build.MODEL");
        // the 2026 Lynk 08 checked on a car (2026-12-02: Build.MODEL DX11-A1, PRODUCT DHU065L, INFO_MODEL 999722 as on the
        // Galaxy E5): before the guard that keeps other DX11 builds off the 2023 protocol
        if (m.equals(LYNK_08_2026_BUILD)) return new Identification(Model.LYNK_08_2026, "Build.MODEL");
        if (otherDx11Build(m, buildProduct)) return UNKNOWN;
        // only the build checked on a car (2026-12-02: Build.MODEL P145-A1-E04, Build.PRODUCT DHU650G, INFO_MODEL
        // 512068); other suffixed P145 builds stay generic until one is checked
        if (m.equals(STARSHIP_7_BUILD)) return new Identification(Model.STARSHIP_7, "Build.MODEL");
        // Owner-confirmed 2025 Starship 7, Android 9 / IHU039G. Match the bare model only, not P145 variants
        // or the overseas EX5 EM-i identified by its product platform.
        if (m.equals("p145")) return new Identification(Model.STARSHIP_7_2025, "Build.MODEL");
        // Owner-supplied diagnostic, 2026-12-02: Android 9 FS12-A1 / IHU040G. The head-unit product is not
        // a vehicle platform code; do not rename all P145 / EX5 EM-i cars as the reference APK did.
        if (m.equals("fs12-a1")) return new Identification(Model.GALAXY_L6_EMI, "Build.MODEL");
        // Checked on real car 2026-12-03: Android 9 ECARX E02 (Build.PRODUCT IHU801G).
        // ro.product.model is E22H, while ECARX framework exposes Build.MODEL with underscore trim suffixes
        // (e.g. "E22H___7", "E22H___5", "E22H___4"). Exclude dash-suffixed variants like "E22H-B1" (aligned with
        // EX2/E245) as well as overseas EX2 (E22) and generic IHU801G builds.
        if (e22hCode(m)) return new Identification(Model.XINGYUAN, "Build.MODEL");
        // Diagnostic exports 2026-12-08: SiEngine SE1000 PHEVs (DS11 Lynk & Co 07, P171 Galaxy Xingyao 8).
        if (isLynk07Code(m)) return new Identification(Model.LYNK_07, "Build.MODEL");
        if (platform == VehiclePlatform.LYNK_07) return new Identification(Model.LYNK_07, "Build.PRODUCT");
        if (isXingyao8Code(m)) return new Identification(Model.GALAXY_XINGYAO_8, "Build.MODEL");
        if (platform == VehiclePlatform.GALAXY_XINGYAO_8) return new Identification(Model.GALAXY_XINGYAO_8, "Build.PRODUCT");
        // Owner-supplied diagnostic 2026-11-25: Build.MODEL se1000_e335_slave, PRODUCT se1000_e335_slave_car,
        // Android 11, pure EV. Match the e335 code on either build field, ahead of the generic Geely-name checks.
        if (isZ20Code(m)) return new Identification(Model.LYNK_Z20, "Build.MODEL");
        if (platform == VehiclePlatform.LYNK_Z20) return new Identification(Model.LYNK_Z20, "Build.PRODUCT");
        if (oldDx11Code(m)) return new Identification(Model.LYNK_08, "Build.MODEL");
        if (platform == VehiclePlatform.LYNK_08) return new Identification(Model.LYNK_08, "Build.PRODUCT");
        if (m.equals("e245")) return new Identification(Model.GALAXY_E5, "Build.MODEL");
        // Some EM-i builds also call themselves Geely EX5.
        if (platform == VehiclePlatform.EX5_EMI) return new Identification(Model.EX5_EMI, "Build.PRODUCT");
        Model named = geelyName(m);
        if (named != null) return new Identification(named, "Build.MODEL");
        if (platform == VehiclePlatform.EX2) return new Identification(Model.EX2, "Build.PRODUCT");
        if (m.contains("e245-")) return UNKNOWN;
        if (platform == VehiclePlatform.EX5 && m.isEmpty() && info.equals("999722"))
            return new Identification(Model.GALAXY_E5, "Build.PRODUCT + VHAL INFO_MODEL");
        // The 2026 Lynk 08 also bears the same marketing name. Only an exact old-generation identifier
        // selects DX11 telemetry when the product is unknown. A driver can still pick the profile manually.
        if (platform == null && oldDx11Code(info)) return new Identification(Model.LYNK_08, "VHAL INFO_MODEL");
        if (platform == null && isLynk08Name(m)) return new Identification(Model.LYNK_08, "Build.MODEL", true);
        if (platform == null && isLynk08Name(info)) return new Identification(Model.LYNK_08, "VHAL INFO_MODEL", true);
        named = geelyName(info);
        return named == null ? UNKNOWN : new Identification(named, "VHAL INFO_MODEL");
    }

    static final String STARSHIP_7_BUILD = "p145-a1-e04", LYNK_08_2026_BUILD = "dx11-a1", LYNK_10_EV_BUILD = "e371-a2";

    /** Z20's build model is se1000_e335_slave; accept the bare e335 code too (normalized lower-case). */
    private static boolean isZ20Code(String model) {
        return model.equals("e335") || model.equals("se1000_e335_slave");
    }

    private static boolean isLynk07Code(String model) {
        return model.equals("ds11") || model.equals("se1000_ds11_slave");
    }

    private static boolean isXingyao8Code(String model) {
        return model.equals("p171") || model.equals("se1000_p171_slave");
    }

    private static boolean isSiEngineModel(Model m) {
        return m == Model.LYNK_08 || m == Model.LYNK_07 || m == Model.GALAXY_XINGYAO_8 || m == Model.LYNK_Z20;
    }

    private static boolean oldDx11Code(String model) {
        return model.equals("dx11") || model.equals("se1000_dx11_slave");
    }

    private static boolean e22hCode(String model) {
        return model.equals("e22h") || model.startsWith("e22h_");
    }

    private static boolean otherDx11Build(String model, String product) {
        return (model.startsWith("dx11-") && !model.equals(LYNK_08_2026_BUILD)) || VehiclePlatform.isDx11Variant(product);
    }

    private static boolean isLynk08Name(String name) {
        String compact = name.replace(" ", "");
        return compact.equals("领克08") || compact.equals("领克08em-p")
                || compact.equals("lynk&co08") || compact.equals("lynk&co08em-p");
    }

    private static Model geelyName(String name) {
        if (name.equals("galaxy e5") || name.equals("geely galaxy e5")
                || name.replace(" ", "").equals("银河e5")) return Model.GALAXY_E5;
        if (name.contains("ex5 em-i") || name.contains("ex5 emi")) return Model.EX5_EMI;
        if (name.contains("ex5")) return Model.EX5;
        if (name.contains("ex2")) return Model.EX2;
        if (name.contains("xingyuan") || name.replace(" ", "").contains("星愿")) return Model.XINGYUAN;
        return null;
    }

    /** Nominal kWh: cells x Ah x nominal cell voltage (weighted for mixed LFP + NCM packs); NaN unless both are known. */
    static double nominalKwh(int cells, double ah) {
        if (!usesE245Protocols() || cells <= 0 || !Double.isFinite(ah) || ah <= 0) return Double.NaN;
        if (isMixedPack() && cells == mixedCellCount) {
            int lfp = cells - mixedNmcCount;
            return (lfp * CELL_V + mixedNmcCount * NMC_NOMINAL_V) * ah / 1000d;
        }
        return cells * ah * nominalCellVolts() / 1000d;
    }

    /** A cell above this is no LFP (its charge limit is 3.65 V): the pack is an NMC one (unless mixed-chemistry). */
    static final double NMC_CELL_V = 3.75, NMC_NOMINAL_V = 3.65;
    static final String KEY_CHEMISTRY = "packChemistry";
    static final String KEY_MIXED_CELLS = "packMixedNmcCells";
    private static volatile boolean nmc;
    private static volatile int mixedCellCount, mixedNmcCount;
    private static volatile boolean[] mixedNmcMask;

    /**
     * The nominal cell voltage: 3.2 V (LFP, the Galaxy E5 and EX5) unless a cell was ever seen above NMC_CELL_V, then
     * 3.65 V (NMC). Owner, 2026-12-01: the 3.2 V was fixed in the code, wrong for any NMC model added later.
     */
    static double nominalCellVolts() { return nmc ? NMC_NOMINAL_V : CELL_V; }

    static boolean nmcPack() { return nmc && !isMixedPack(); }

    /** True when a clean bimodal LFP + NCM (AB) pack has been observed and persisted for the active route/mode. */
    static boolean isMixedPack() {
        boolean[] m = mixedNmcMask;
        int total = mixedCellCount, hi = mixedNmcCount;
        return m != null && total >= CellChemistry.MIN_TOTAL_CELLS && m.length == total + 1 && hi > 0 && hi < total;
    }

    static int mixedCellCount() { return isMixedPack() ? mixedCellCount : 0; }
    static int mixedNmcCount() { return isMixedPack() ? mixedNmcCount : 0; }
    static int mixedLfpCount() { return isMixedPack() ? mixedCellCount - mixedNmcCount : 0; }

    /** Returns a copy of the persisted 1-based NCM cell mask when it matches {@code cellCount}, else null. */
    static boolean[] mixedNmcMask(int cellCount) {
        boolean[] m = mixedNmcMask;
        if (m == null || cellCount < CellChemistry.MIN_TOTAL_CELLS || m.length != cellCount + 1) return null;
        return java.util.Arrays.copyOf(m, m.length);
    }

    /** The highest cell now (V): one above NMC_CELL_V marks the pack NMC for good (superseded if a mixed pack is detected). */
    static void observeCellMax(double volts) {
        if (!usesE245Protocols() || nmc || isMixedPack() || !(volts > NMC_CELL_V && volts < 4.5)) return;
        nmc = true;
        android.content.SharedPreferences p = store;
        if (p != null) p.edit().putBoolean(packKey(KEY_CHEMISTRY), true).apply();
    }

    /** Learns and persists a clean mixed-chemistry (AB) NCM cell mask from a full cell voltage array (mV). */
    static synchronized void observeCellVoltages(int[] cellVoltagesMv) {
        if (cellVoltagesMv == null || cellVoltagesMv.length < CellChemistry.MIN_TOTAL_CELLS) return;
        applyMixedMask(CellChemistry.detectPersistableMask(cellVoltagesMv), cellVoltagesMv.length);
    }

    /** Learns and persists a clean mixed-chemistry (AB) NCM cell mask from complete live cell samples. */
    static synchronized void observeCellSamples(java.util.List<VehicleBatteryReader.CellSample> samples, int expectedCellCount) {
        if (samples == null || expectedCellCount < CellChemistry.MIN_TOTAL_CELLS) return;
        applyMixedMask(CellChemistry.detectPersistableMask(samples, expectedCellCount), expectedCellCount);
    }

    private static void applyMixedMask(boolean[] detected, int cellCount) {
        if (!CellChemistry.isValidMask(detected, cellCount)) return;
        if (cellCount == mixedCellCount && java.util.Arrays.equals(detected, mixedNmcMask)) return;
        mixedCellCount = cellCount;
        mixedNmcCount = CellChemistry.countMask(detected, cellCount);
        mixedNmcMask = java.util.Arrays.copyOf(detected, detected.length);
        android.content.SharedPreferences p = store;
        if (p != null) p.edit().putString(packKey(KEY_MIXED_CELLS), CellChemistry.encodeMask(cellCount, detected)).apply();
    }

    /** Clears persisted mixed/NMC chemistry detection for the active route/mode so it is re-detected live. */
    static synchronized void clearMixedPack() {
        mixedCellCount = 0;
        mixedNmcCount = 0;
        mixedNmcMask = null;
        nmc = false;
        android.content.SharedPreferences p = store;
        if (p != null) p.edit().remove(packKey(KEY_MIXED_CELLS)).remove(packKey(KEY_CHEMISTRY)).apply();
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

    static final String KEY_MODEL = "vehicleModel", KEY_USABLE = "usableWh", KEY_SOC_WINDOW = "socWindow", KEY_RATED_POINTS = "ratedRangePoints", AUTO = "auto";
    private static final long RATED_SAVE_MS = 60_000L;
    private static final RatedRangeEstimate rated = new RatedRangeEstimate();
    private static volatile long ratedSavedAt;
    private static volatile boolean ratedDirty;

    /** Detects the model, applies the driver's pinned model and restores the usable window seen before. */
    static synchronized void init(android.content.Context context) {
        android.content.SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(I18n.PREFS, android.content.Context.MODE_PRIVATE);
        if (store != null) return; // The service and activity share one identity, including late VHAL results.
        store = prefs;
        otherDx11Generation = otherDx11Build(norm(android.os.Build.MODEL), android.os.Build.PRODUCT);
        Identification build = identify(android.os.Build.MODEL, android.os.Build.PRODUCT, null);
        model = build.model;
        modelSource = build.source;
        familyNameOnly = build.familyNameOnly;
        manualModel = modelOf(prefs.getString(KEY_MODEL, AUTO));
        restorePack();
    }

    // Keep the original keys for existing installations. An 08 may already have run the older
    // app as a generic vehicle; its old E245-derived SOC window is not evidence about this pack.
    // When TCAM SSH is active, keep TCAM learned values under a separate "tcam." prefix so TCAM and non-TCAM never mix.
    private static String basePackKey(String key) {
        if (uses800vPackSignals()) return "e371." + key;
        if (usesE245Protocols()) return key;
        return (usesLynk08Signals() ? "lynk08." : usesE22hCapiSignals() ? "e22h." : "unmatched.") + key;
    }

    private static String packKey(String key) {
        String base = basePackKey(key);
        return TcamChannel.isActive() ? "tcam." + base : base;
    }

    /** Reloads per-pack learned state when switching between TCAM and non-TCAM modes so they never mix. */
    static synchronized void reloadPackForCurrentMode() {
        double liveAh = seenAh, liveReportedWh = reportedWh;
        restorePack();
        // Keep live hardware constants already observed from VHAL/APVP (they only emit on change while parked).
        if (Double.isFinite(liveAh)) seenAh = liveAh;
        if (Double.isFinite(liveReportedWh)) reportedWh = liveReportedWh;
    }

    /** Clears non-TCAM learned pack estimates (usableWh, socWindow, ratedRangePoints) after user confirms cleanup. */
    static synchronized boolean hasNonTcamLearnedPrefs() {
        android.content.SharedPreferences p = store;
        if (p == null) return false;
        return p.contains(basePackKey(KEY_USABLE))
                || p.contains(basePackKey(KEY_SOC_WINDOW))
                || p.contains(basePackKey(KEY_RATED_POINTS));
    }

    static synchronized void clearNonTcamLearnedPrefs() {
        android.content.SharedPreferences p = store;
        if (p != null) {
            p.edit()
                    .remove(basePackKey(KEY_USABLE))
                    .remove(basePackKey(KEY_SOC_WINDOW))
                    .remove(basePackKey(KEY_RATED_POINTS))
                    .remove(basePackKey(KEY_CHEMISTRY))
                    .remove(basePackKey(KEY_MIXED_CELLS))
                    .apply();
        }
        if (!TcamChannel.isActive()) restorePack();
    }

    private static void restorePack() {
        nmc = false;
        mixedCellCount = 0;
        mixedNmcCount = 0;
        mixedNmcMask = null;
        flowWhPerSoc = Double.NaN;
        seenCells = 0;
        seenSensors = 0;
        maxSensor = 0;
        seenAh = reportedWh = Double.NaN;
        usableWh = 0;
        socMin = socMax = Double.NaN;
        ratedSavedAt = 0;
        ratedDirty = false;
        rated.load(null);
        BatterySettings.defaultCurrency = chinaMarket() ? "CNY" : "THB";
        android.content.SharedPreferences p = store;
        if (p == null) return;
        nmc = usesE245Protocols() && p.getBoolean(packKey(KEY_CHEMISTRY), false);
        String rawMixed = p.getString(packKey(KEY_MIXED_CELLS), "");
        boolean[] restoredMixed = CellChemistry.decodeMask(rawMixed);
        if (restoredMixed != null) {
            int n = CellChemistry.decodeCellCount(rawMixed);
            mixedCellCount = n;
            mixedNmcCount = CellChemistry.countMask(restoredMixed, n);
            mixedNmcMask = restoredMixed;
        }
        usableWh = p.getInt(packKey(KEY_USABLE), 0);
        String[] w = p.getString(packKey(KEY_SOC_WINDOW), "").split(",");
        if ((usesE245Protocols() || TcamChannel.isActive()) && w.length == 2) try {
            double min = Double.parseDouble(w[0]), max = Double.parseDouble(w[1]);
            if (min >= 0 && min < max && max <= 100) { socMin = min; socMax = max; }
        } catch (NumberFormatException ignored) { }
        rated.load(p.getString(packKey(KEY_RATED_POINTS), null));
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
    static Model manualChoice() { return manualModel; }

    static synchronized void applyIdentity(Identification identity) {
        if (!acceptsIdentity(identity)) return;
        String previous = packKey("");
        model = identity.model;
        modelSource = identity.source;
        familyNameOnly = identity.familyNameOnly;
        if (!previous.equals(packKey(""))) restorePack();
        BatterySettings.defaultCurrency = chinaMarket() ? "CNY" : "THB";
    }

    static boolean acceptsIdentity(Identification found) {
        return found.model != Model.GENERIC
                && !(found.familyNameOnly && model == Model.LYNK_08 && !familyNameOnly);
    }

    static synchronized void setDetectedModel(Model m) {
        String previous = packKey("");
        model = m == null ? Model.GENERIC : m;
        familyNameOnly = false;
        if (!previous.equals(packKey(""))) restorePack();
        BatterySettings.defaultCurrency = chinaMarket() ? "CNY" : "THB";
    }

    static synchronized void setManual(Model m) {
        String previous = packKey("");
        manualModel = m;
        if (!previous.equals(packKey(""))) restorePack();
    }

    /** Frame 0 of the cell struct; the latest count wins (a reconnect re-reads it). */
    static synchronized void observeCells(int cells) {
        if (cells > 0 && cells <= MAX_CELLS) seenCells = cells;
    }

    /** HvBattCap (Ah). */
    static synchronized void observeCapacity(double ah) {
        if (Double.isFinite(ah) && ah > 0) seenAh = ah;
    }

    /** Head-unit capacity in Wh. It may change, and is neither a nameplate nor a usable window. */
    static synchronized void observeNominalWh(double wh) {
        if (usesLynk08Signals()) reportedWh = Double.isFinite(wh) && wh >= 1000 && wh <= 300_000 ? wh : Double.NaN;
    }

    /** HvBattCellTNr: the number of temperature sensors. */
    static synchronized void observeSensorCount(int count) {
        if (count > 0 && count <= MAX_SENSORS) seenSensors = count;
    }

    /** A sensor number on the temperature multiplex, for cars without HvBattCellTNr. */
    static synchronized void observeSensorNumber(int number) {
        if (number > maxSensor && number <= MAX_SENSORS) maxSensor = number;
    }

    /**
     * The BMS's usable window (HvBattEgyAvlDcha1 + HvBattEgyAvlChrg1, Wh). Saved when it moves by 100 Wh or more, so a
     * restart has it before the first CAN read without writing prefs every 30 s.
     */
    static synchronized void observeUsableEnergy(double wh) {
        if (!Double.isFinite(wh) || wh < 1000 || wh > 300_000) return;
        int rounded = (int) Math.round(wh), before = usableWh;
        usableWh = rounded;
        android.content.SharedPreferences p = store;
        if (p != null && Math.abs(rounded - before) >= 100) p.edit().putInt(packKey(KEY_USABLE), rounded).apply();
    }

    /** SOC and the car's rated remaining range at the same moment, for the rated range estimate; saved at most once a minute. */
    static synchronized void observeRatedRemain(double soc, double remainKm, long ts) {
        if (rated.observe(soc, remainKm, ts)) ratedDirty = true;
        if (!ratedDirty || ts - ratedSavedAt < RATED_SAVE_MS) return;
        ratedDirty = false;
        ratedSavedAt = ts;
        android.content.SharedPreferences p = store;
        if (p != null) p.edit().putString(packKey(KEY_RATED_POINTS), rated.save()).apply();
    }

    private static volatile double socMin = Double.NaN, socMax = Double.NaN;

    /**
     * HvBattSocLimMin / Max (CAN 0x293): the SOC window the BMS lets the car use. The cluster shows the BMS SOC inside it,
     * (SOC - min) / (max - min): with 3 .. 100 % on the Galaxy E5 this matched the cluster on 110 of 111 EVCC fleet logs
     * (the other one off by 1 %, a reading taken mid-change). Saved so it is known while the CAN frame is not forwarded.
     */
    static synchronized void observeSocWindow(double min, double max) {
        if ((!usesE245Protocols() && !TcamChannel.isActive()) || !(min >= 0 && min < max && max <= 100)) return;
        boolean changed = Math.abs(min - socMin) > 0.01 || Math.abs(max - socMax) > 0.01 || Double.isNaN(socMin);
        socMin = min; socMax = max;
        android.content.SharedPreferences p = store;
        if (changed && p != null) p.edit().putString(packKey(KEY_SOC_WINDOW), min + "," + max).apply();
    }

    /** The cluster's SOC for a BMS SOC (one decimal more than the cluster); NaN until the window is known. */
    static double displaySoc(double bmsSoc) {
        // FS12-A1 reports 47 % on the cluster with BMS 47.4 %. Mapping through its 3..100 window would
        // incorrectly show 45.8 %. Use the explicit cluster signal, without inventing fractional precision.
        if (readsCapiHybridTelemetry()) return Double.NaN;
        if (bmsSocIsDisplayedSoc()) return Double.isFinite(bmsSoc) ? Math.max(0, Math.min(100, bmsSoc)) : Double.NaN;
        double min = socMin, max = socMax;
        if (!Double.isFinite(bmsSoc) || !(max > min)) return Double.NaN;
        return Math.max(0, Math.min(100, (bmsSoc - min) / (max - min) * 100));
    }

    static double socWindowMin() { return socMin; }
    static double socWindowMax() { return socMax; }

    /** The BMS's usable window in Wh (live, else the last one seen); 0 until the first CAN read. */
    static int usableWh() { return usableWh; }

    static Model model() {
        Model m = manualModel;
        return m != null ? m : model;
    }

    static boolean modelManual() { return manualModel != null; }

    /**
     * Whether read-only DoIP/UDS 0x22 diagnostics (BECM SOH 496D and the verified E245 checkup set through
     * geely_dxapp / Dxapp's VehicleDiagIF) can be read in Park. Verified on both export EX5 and China Galaxy E5
     * (whose OEM SDK lives at /system/app/geely_dxapp/geely_dxapp.apk).
     */
    static boolean becmSohReadable() {
        Model m = model();
        return usesE245Protocols() && (m == Model.GALAXY_E5 || m == Model.EX5 || m == Model.EX5_EMI || m == Model.EX2);
    }

    /** A China-market car: prices in CNY by default. */
    private static boolean chinaMarket() {
        return !usesE245Protocols() || model == Model.GALAXY_E5 || model == Model.STARSHIP_7 || model == Model.LYNK_08_2026
                || model == Model.GALAXY_L6_EMI || model == Model.STARSHIP_7_2025 || model == Model.XINGYUAN
                || model == Model.LYNK_10_EV;
    }

    /** The 2026 Galaxy Starship 7 EM-i on the E245 data paths: a plug-in hybrid (see the capabilities below). */
    private static boolean starship7() { return usesE245Protocols() && model() == Model.STARSHIP_7; }

    /**
     * The GEEA 3.0 plug-in hybrids on the E245 data paths: the 2026 Galaxy Starship 7 (P145-A1-E04) and the 2026 Lynk 08
     * (DX11-A1). Both carry the E245 APVP names and CAN layout (their DBCs 24R3U1 / 26R1U10 match bit for bit, but for
     * TotDstTrvld), with a combined RANGE_REMAINING and dead thermal powers (EVCC fleet logs, 2026-12-02).
     */
    private static boolean geea3Hybrid() {
        return usesE245Protocols() && (model() == Model.STARSHIP_7 || model() == Model.LYNK_08_2026);
    }

    enum Route { E245, DX11, E22H, UNMATCHED }

    static Route routeFor(Model detected, Model selected) {
        return routeFor(detected, selected, familyNameOnly);
    }

    static Route routeFor(Model detected, Model selected, boolean familyOnly) {
        if (otherDx11Generation || (familyOnly && selected == null)) return Route.UNMATCHED;
        if ((detected == Model.GALAXY_L6_EMI || detected == Model.STARSHIP_7_2025 || detected == Model.XINGYUAN
                || detected == Model.LYNK_10_EV)
                && selected != null && selected != detected)
            return Route.UNMATCHED;
        // a 2026 Lynk 08 never reads through the 2023 DX11 or other SiEngine vendor ids, even when picked by hand
        if (detected == Model.LYNK_08_2026 && isSiEngineModel(selected))
            return Route.UNMATCHED;
        // SiEngine SE1000 platforms (DX11, DS11, P171, E335) share the VHAL route but have distinct APVP tables
        // and capabilities; manual overrides away from a detected SiEngine car stay unmatched rather than misrouting.
        if (isSiEngineModel(detected) && selected != null && selected != detected)
            return Route.UNMATCHED;
        Model active = selected == null ? detected : selected;
        if (isSiEngineModel(active)) return Route.DX11;
        if (active == Model.XINGYUAN) return Route.E22H;
        return Route.E245;
    }

    static Route route() { return routeFor(model, manualModel); }
    static boolean usesLynk08Signals() { return route() == Route.DX11; }
    static boolean usesE22hCapiSignals() { return route() == Route.E22H; }
    /** E22H has no native fallback, including when a mismatched model is selected manually. */
    static boolean usesEvccOnlySignals() { return usesE22hCapiSignals() || model == Model.XINGYUAN; }
    static boolean usesE245Protocols() { return route() == Route.E245; }
    /** Whether the built-in localhost VHAL (:40004) / APVP (:40005) gRPC daemons exist on this vehicle route. */
    static boolean hasNativeGrpcStreams() { return usesE245Protocols() || usesLynk08Signals(); }
    /** Android 9 CAPI hybrids (FS12-A1 / bare P145) have no native VHAL gRPC :40004 service; APVP :40005 still runs. */
    static boolean hasNativeVhalStream() { return hasNativeGrpcStreams() && !readsCapiHybridTelemetry(); }
    /** APVP signal config filename under /vendor/etc/transfers/libapvp for SiEngine (Route.DX11) vehicles. */
    static String dx11ApvpTableName() {
        Model m = model();
        if (m == Model.LYNK_Z20) return "e335_cn_apvp_signal_config.json";
        if (m == Model.LYNK_07) return "ds11_cn_apvp_signal_config.json";
        if (m == Model.GALAXY_XINGYAO_8) return "p171_cn_apvp_signal_config.json";
        return "dx11_cn_apvp_signal_config.json";
    }
    /**
     * Real-car verified on Z20 (2026-12-03, ShowTypOfDTESet=2 dynamic): APVP DstEstimdToEmptyForDrvgElec (394 km at
     * 74 % SOC) is always the CLTC rated remaining range, and DstEstimdToEmptyForTarSoc1 / VHAL 0x21607338 (422 km)
     * is the full range at the configured charge target SOC.
     */
    static boolean usesDirectRatedRangeSignal() { return usesLynk08Signals() && !hasCombustionEngine(); }
    /**
     * Real-car verified on Z20 (2026-12-03), P171 Galaxy Xingyao 8 & DS11 Lynk & Co 07 (2026-12-08): VHAL
     * TIRE_TEMPERATURE (0x27607477) carries a -100 °C offset on Z20/P171 (-73..-81 °C) and a glitchy FL reading
     * on DS11 (250.12 °C), while APVP LeFrnt/RiFrnt/LeRe/RiReTireMsgT report exact °C on all three.
     */
    static boolean usesApvpTireTemps() { return usesLynk08Signals() && model() != Model.LYNK_08; }
    /** Pure-EV single traction bus: WhlMotSys carries the sole traction motor (IsgUDc/Idc stay 0 V / 0 A). */
    static boolean usesWhlMotSingleMotor() {
        return (usesLynk08Signals() && !hasCombustionEngine()) || uses800vPackSignals();
    }
    /** Charge target SOC comes from APVP/CAN BookChrgnTarValFb (Z20, DS11, P171 lack VHAL 559968916; E371-A2 Prpsn* stays 0). */
    static boolean usesApvpChargeTargetFeedback() {
        return (usesLynk08Signals() && model() != Model.LYNK_08) || uses800vPackSignals();
    }
    /** Newer SiEngine SE1000 builds (Z20, DS11, P171) report cluster SOC on VHAL 0x2160805e (559972446) instead of DX11's 559972461. */
    static boolean usesNewSiEngineClusterSoc() {
        return usesLynk08Signals() && model() != Model.LYNK_08;
    }
    /** 800 V GEEA 3.0 pure EV (E371-A2): HvBattUDc is halved and HvBattIDc1 is dead zero; use 800 V / 900 V signals. */
    static boolean uses800vPackSignals() { return usesE245Protocols() && model() == Model.LYNK_10_EV; }
    /** 4-header cell UI struct (cells = frames - 4) and GB/T 32960 temperature struct (sensors = frames - 3). */
    static boolean uses32960CellTelemetry() { return uses800vPackSignals(); }
    /** VHAL PERF_VEHICLE_SPEED is already reported in km/h (5.00 vs VehSpdLgtA 1.17-1.27 m/s on E371-A2). */
    static boolean perfVehicleSpeedIsKmh() { return uses800vPackSignals(); }
    /** Read SENSOR_TYPE_ENDURANCE_MILEAGE_EV ahead of VHAL RANGE_REMAINING (combined on hybrids; ERROR on E371-A2). */
    static boolean prefersElectricEnduranceRange() { return rangeRemainingIsCombined() || uses800vPackSignals(); }
    /** Subscribes CAN ClimaPwrCns / HvBattClimaPwr diagnostic rows on the data sheet. */
    static boolean readsClimatePowerSignals() { return readsCapiHybridTelemetry() || uses800vPackSignals(); }
    static boolean supportsCanOdometerOverride() { return usesLynk08Signals(); }
    static boolean hasNativeCarPropertyReadings() { return usesLynk08Signals(); }
    // CAPI hybrids and E371-A2 require their own audited DBC gates; never attach the E245 raw CAN layout there.
    static boolean usesE245CanLayout() {
        return usesE245Protocols() && !readsCapiHybridTelemetry() && !uses800vPackSignals();
    }
    static boolean usesL6CanLayout() { return usesE245Protocols() && model() == Model.GALAXY_L6_EMI; }
    static boolean usesP145CanLayout() { return usesE245Protocols() && model() == Model.STARSHIP_7_2025; }
    static boolean hasNativeCanStream() { return usesE245CanLayout() || usesL6CanLayout() || usesP145CanLayout(); }
    static boolean readsCapiHybridTelemetry() {
        return usesE245Protocols() && (model() == Model.GALAXY_L6_EMI || model() == Model.STARSHIP_7_2025);
    }
    /** L6 has verified AdaptAPI cluster fields; bare P145 reads its own APVP cluster / fuel signals. */
    static boolean hasAdaptApiHybridCluster() { return readsCapiHybridTelemetry() && model() == Model.GALAXY_L6_EMI; }
    static boolean hasApvpHybridFuelReadings() { return readsCapiHybridTelemetry() && model() == Model.STARSHIP_7_2025; }
    /** Both Android 9 CAPI hybrids report 150000 Wh placeholders for capacity and energy left. */
    static boolean batteryLevelIsUnreported() { return readsCapiHybridTelemetry(); }
    static boolean reportsPackCapacity() { return usesLynk08Signals(); }

    /** Positive pack current = discharge out of the pack, negative = charge/regen in (verified live on E245, DX11 and E22H AC charge). */
    static boolean hasVerifiedCurrentDirection() { return usesE245Protocols() || usesLynk08Signals() || usesE22hCapiSignals(); }

    static boolean hasLfpReference() { return usesE245Protocols() && !nmc && !isMixedPack(); }

    /** Whether to draw the 3D pack schematic and live energy-flow overlay. */
    static boolean showsPackSchematic() { return usesE245Protocols() || usesLynk08Signals() || usesE22hCapiSignals(); }

    /** EX5/E245-specific pack defaults (118 cells, 12 named temperature sensor positions, per-cell view layout). */
    static boolean hasEx5PackDrawing() { return usesE245Protocols(); }

    /**
     * The car exposes no BMS cell/SOH/window detail: no cell voltages, multi-point pack temperatures, SOH, BMS SOC
     * window, BMS energy left or room to full. Applies to DX11 (2023 Lynk & Co 08 EM-P) and E22H (Geome Xingyuan,
     * which reports pack average temperature only). The pages leave these out (no SOH figure, no Cells view, no Health page).
     */
    static boolean bmsDetailNotReported() { return usesLynk08Signals() || usesE22hCapiSignals(); }

    /**
     * The pages leave out what the car does not give instead of showing "--" (owner, 2026-12-02, on the Lynk 08: what
     * cannot be had is not shown at all). A value that comes later (a charge, a fit, a measurement) appears then.
     */
    static boolean hidesUnavailableReadings() {
        return usesLynk08Signals() || usesE22hCapiSignals() || geea3Hybrid() || readsCapiHybridTelemetry()
                || uses800vPackSignals();
    }

    /** The Cells view (cell voltages and sensor temperatures) has something to show on this car. */
    static boolean showsCellsView() {
        TcamSnapshot tcam = TcamChannel.latestFresh();
        return !bmsDetailNotReported() || (TcamChannel.isActive() && tcam != null && (tcam.cellCount() > 0 || tcam.tempSensorCount() > 0));
    }

    /** The Health page (SOH and the BMS's usable energy over time) has something to show on this car. */
    static boolean showsHealthPage() { return !bmsDetailNotReported() || TcamChannel.isActive(); }

    /** The car has no 12 V battery sensor SOC (DX11 and E22H report the 12 V system voltage only). */
    static boolean lvSocNotReported() {
        // the Starship 7's 12 V sensor sends BattSocRaw 0 % and BattURaw 5 V (APVP and CAN, 2026-12-02): no sensor
        return usesLynk08Signals() || usesE22hCapiSignals() || starship7();
    }

    /** A plug-in hybrid: the engine can drive the wheels or charge the pack, so driving use counts electric km only. */
    static boolean hasCombustionEngine() {
        return (usesLynk08Signals() && model() != Model.LYNK_Z20) || geea3Hybrid() || readsCapiHybridTelemetry();
    }

    /**
     * VHAL RANGE_REMAINING is the combined electric + fuel range (Starship 7: 319 = 198 electric + 121 fuel,
     * 2026-12-02): the electric range is SENSOR_TYPE_ENDURANCE_MILEAGE_EV, and the combined one is shown as such.
     */
    static boolean rangeRemainingIsCombined() { return geea3Hybrid() || readsCapiHybridTelemetry(); }

    /**
     * The rated-condition range and the range at the charge target (DstEstimdToEmptyForDrvgElecPred / ForTarSoc1)
     * read 0 here whatever the charge (APVP and CAN, 2026-12-02): a 0 is "not given", not an empty pack.
     */
    static boolean zeroRangeIsUnreported() { return geea3Hybrid() || readsCapiHybridTelemetry(); }

    /** Verified boot-time empty fuel pair on the GEEA 3 hybrids only, not an Android 9 empty tank. */
    static boolean zeroFuelPairIsUnreported() { return geea3Hybrid(); }

    /** The car's own DBC puts TotDstTrvld in ZCU_CANFD2 0x3F (0x103 there is a head-unit settings frame). */
    static boolean totDistanceInZcu2Frame3F() { return geea3Hybrid(); }

    /**
     * Cabin climate and battery thermal loads come from the energy-distribution signals ({@code AcEgyDistbn} /
     * {@code ThmEgyDistbn}, mapped to VHAL {@code TRIP_ED_CLIMATE_ENERGY_FLOW} / {@code TRIP_ED_BATTERY_ENERGY_FLOW}
     * on the 2026 Starship 7) rather than {@code HvCabinThermPwrCns} / {@code HvBattThermPwrCns}, which stay 0 W or
     * are absent on these hybrids. Verified on live P145-A1-E04 (2026-12-03, PTC heating) and real-car diagnostics for
     * bare P145 (2026-12-03) and FS12-A1 (2026-12-02, A/C cooling).
     */
    static boolean usesEnergyDistributionThermalLoads() {
        return usesE245Protocols() && (model() == Model.STARSHIP_7 || readsCapiHybridTelemetry());
    }

    /**
     * Cabin climate and battery thermal HV loads are not separately reported on DX11-A1 (keeps them hidden until
     * AcEgyDistbn / ThmEgyDistbn are verified on a live car with HVAC active) or E22H (exposes only a coarse
     * unverified AC power byte in 0x2870035c and no battery thermal power).
     */
    static boolean thermalPowerNotReported() {
        return (geea3Hybrid() && !usesEnergyDistributionThermalLoads()) || usesE22hCapiSignals()
                || uses800vPackSignals();
    }

    /**
     * The cluster's SOC is the BMS SOC itself (DX11-A1: 86.65 -> 87, 54.55 -> 55, 25.85 -> 26 in 25 fleet logs; Starship 7:
     * 98.65 -> 99; E371-A2: 35.95 -> 36 with 2..100 window): no mapping through the CAN SOC window.
     */
    static boolean bmsSocIsDisplayedSoc() { return geea3Hybrid() || uses800vPackSignals(); }

    /** Fuel level and range, combined range and engine speed are read on the E245 paths (VHAL + APVP). */
    static boolean readsE245HybridTelemetry() { return geea3Hybrid() || readsCapiHybridTelemetry(); }

    /**
     * Verified live on FS12-A1 (2026-12-03 drive + parked engine start): {@code IsgUDc}/{@code IsgIDc} carries the
     * P3 traction motor (+5.7 kW drive, -1.7 kW regen; 0 A during parked engine start), while
     * {@code ElecMot2UDc}/{@code ElecMot2IDc} (bus1 0x482/0x489, identical across AC/E2/E4/E7/91/B0 catalogs)
     * carries the P1 generator/starter (+1.0 kW crank, -2.6 kW generation; 0 A during EV drive). Bare P145 stays on
     * {@code WhlMotSys} until verified during a live drive.
     */
    static boolean usesElecMot2DualMotor() { return usesE245Protocols() && model() == Model.GALAXY_L6_EMI; }

    /**
     * The odometer comes in whole km only (no CAN 0.1 km feed): trips refine it by integrating the speed between the
     * counter's steps (OdometerRefiner).
     */
    static boolean refinesOdometerBySpeed() { return usesLynk08Signals(); }

    /** Cells to draw: the count the BMS reported, else 118 (the EX5 drawing) until the first struct. */
    static int cellCount() {
        int seen = seenCells;
        return seen > 0 ? seen : hasEx5PackDrawing() ? 118 : 0;
    }

    static int seenCells() { return seenCells; }

    /** HvBattCap in Ah; NaN until reported. */
    static double capacityAh() { return seenAh; }

    /** Temperature sensors: HvBattCellTNr, else the highest number seen, else 12 (the schematic's anchors). */
    static int sensorCount() {
        if (seenSensors > 0) return seenSensors;
        return maxSensor > 0 ? maxSensor : hasEx5PackDrawing() ? 12 : 0;
    }

    /** The estimated rated range at 100 % in km; 0 until the car's readings span enough SOC. */
    static int ratedRangeKm() { return rated.km(System.currentTimeMillis()); }

    /** Rated km per 100 SOC points from the same estimate, for trips without the rated remaining range; NaN until then. */
    static double ratedKmPer100Soc() { return rated.kmPer100Soc(System.currentTimeMillis()); }

    /** Reported pack Wh when available, otherwise the observed cells and chemistry on supported packs. */
    static double energyKwh() { return Double.isFinite(reportedWh) ? reportedWh / 1000 : nominalKwh(seenCells, seenAh); }

    /** Usable Wh per SOC %: the BMS window / 100, the level of the energy left at a SOC ("≈" energy left); NaN until known. */
    static double whPerSoc() {
        int wh = usableWh;
        return wh > 0 ? wh / 100d : Double.NaN;
    }

    private static volatile double flowWhPerSoc = Double.NaN;

    /**
     * Energy that leaves the pack per SOC point, measured over recent drives (EnergyModel.whPerSoc), for SOC changes
     * turned into energy (parking drain, a charge the head unit slept through); the window / 100 until measured. The
     * window over-states a change: the BMS's available energy also climbs as the pack warms on a drive (owner's car,
     * 2026-12-01: the energy left fell 363-373 Wh per point against 433 for the window).
     */
    static double whPerSocFlow() {
        double f = flowWhPerSoc;
        return Double.isFinite(f) ? f : whPerSoc();
    }

    static boolean whPerSocMeasured() { return Double.isFinite(flowWhPerSoc); }

    /** From EnergyLedger after a trip; anything outside 100 .. 5000 Wh per point is not a pack and is dropped. */
    static void setMeasuredWhPerSoc(double wh) { flowWhPerSoc = hasVerifiedCurrentDirection() && wh > 100 && wh < 5000 ? wh : Double.NaN; }

    /** "116 串 · 133.5 Ah · 标称 49.6 kWh" from what the BMS reported; "" before the first struct. */
    static String packSummary() {
        int cells = seenCells;
        double ah = seenAh, kwh = energyKwh();
        java.util.List<String> parts = new java.util.ArrayList<>(3);
        if (cells > 0) parts.add(cells + (I18n.zh() ? " 串" : " cells"));
        if (Double.isFinite(ah)) parts.add(UiFormat.fixed(ah, 1, " Ah"));
        if (Double.isFinite(kwh)) parts.add(I18n.t(reportsPackCapacity() ? "Reported pack capacity" : "nominal") + " " + UiFormat.fixed(kwh, 1, " kWh"));
        return String.join(" · ", parts);
    }

    /** The car's name under the app name: "银河 E5". */
    static String title() { return model().title(); }

    /** An unrecognized profile still has a device-reported model code; this label never selects a protocol. */
    static String displayTitle(Model selected, String buildModel, String buildProduct, boolean chinese) {
        if (selected != Model.GENERIC) return chinese ? selected.zh : selected.en;
        for (String raw : new String[]{buildModel, buildProduct}) {
            if (raw == null) continue;
            String code = raw.trim().replaceAll("[\\p{Cntrl}]+", " ");
            if (!code.isEmpty() && !"unknown".equalsIgnoreCase(code) && !"null".equalsIgnoreCase(code)) return code;
        }
        return UiFormat.MISSING;
    }

    /** JSON for the pages. */
    static String json() {
        double kwh = energyKwh(), ah = seenAh;
        int ratedKm = ratedRangeKm();
        return "{\"model\":\"" + model().name() + "\",\"modelName\":" + org.json.JSONObject.quote(title())
                + ",\"packSummary\":\"" + packSummary() + "\",\"cells\":" + cellCount() + ",\"sensors\":" + sensorCount()
                + ",\"seenCells\":" + seenCells + ",\"ah\":" + (Double.isFinite(ah) ? ah : "null")
                + ",\"kwh\":" + (usesE245Protocols() && Double.isFinite(kwh) ? Math.round(kwh * 100) / 100d : "null")
                + ",\"reportedKwh\":" + (Double.isFinite(reportedWh) ? reportedWh / 1000 : "null")
                + ",\"ratedKm\":" + (ratedKm > 0 ? ratedKm : "null") + ",\"usableWh\":" + (usableWh > 0 ? usableWh : "null")
                + ",\"measuredWhPerSoc\":" + (whPerSocMeasured() ? Math.round(flowWhPerSoc * 10) / 10d : "null")
                + ",\"modelSource\":\"" + modelSource + "\",\"modelAuto\":" + !modelManual() + "}";
    }

    /** Test hook: forget everything observed and pinned. */
    static void reset() {
        model = Model.GENERIC; manualModel = null; store = null; modelSource = ""; otherDx11Generation = familyNameOnly = false;
        restorePack();
    }

    private static String norm(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }
}
