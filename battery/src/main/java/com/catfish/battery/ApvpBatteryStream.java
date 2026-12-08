package com.catfish.battery;

import android.util.Log;
import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.okhttp.OkHttpChannelBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.StreamObserver;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Narrow read-only APVP subscription on the head unit's signal transfer service (port 40005, next to the
 * VHAL stream on 40004). The messages are decoded by hand from the wire format: only the few fields the
 * battery pages need are known, so no .proto is generated for this service.
 */
final class ApvpBatteryStream implements AutoCloseable {
    private static final String TAG = "GCP-BatteryAPVP";
    private static final String HOST = "localhost";
    private static final int PORT = 40005;
    private static final String METHOD = "transfer_proto.TransferServer/listenerSignalStream";
    // Read-only unary read, for ShowTypOfDTESet: a control signal the stream never pushes (seen on the car, 2026-12-01)
    private static final String READ_METHOD = "transfer_proto.TransferServer/readSignal";
    private static final long POLL_S = 30;
    private static final int MAX_MESSAGE = 65536;
    static final int CELL_UI_ARRAY = 309332894, CELL_TEMP_ARRAY = 309332892;
    // the BMS's own highest / lowest cell voltage (V); the VHAL cache never carried them on this car
    static final int CELL_U_MAX = 308282814, CELL_U_MIN = 308282816;
    // HvBattCellTInfoHvBattTSnsrNr / HvBattCellTInfoHvBattSnsrT (ids from build 244520); internal keys, never scalars
    static final int CELL_T_SENSOR = 306185635, CELL_T_VALUE = 306185640;
    // Pack and range signals resolved by name from the car's table only (no built-in ids): internal keys outside the
    // APVP id range. HvBattCellTNr (sensor count), ShowTypOfDTESet (range display: 1 rated, 2 dynamic),
    // DstEstimdToEmptyForTarSoc1 (range at the charge target, not at 100 %), DstEstimdToEmptyForDrvgElecPred (the remaining
    // range under rated conditions, in either display mode: 269 km at 60 % on the car, 2026-12-01).
    static final int SENSOR_COUNT = 0x7F000001, RANGE_MODE = 0x7F000002, FULL_RANGE = 0x7F000003, RATED_REMAIN = 0x7F000004,
            SPEED_MS = 0x7F000005; // VehSpdLgtA: vehicle speed in m/s (= PERF_VEHICLE_SPEED, which the VHAL stream never sends here)
    // App keys for DX11-specific measurements: display SOC, electric range, P3 traction motor, hybrid & charging detail.
    static final int DX11_DISPLAY_SOC = 0x7F000006, DX11_ELECTRIC_RANGE = 0x7F000007,
            WHL_MOT_A = 0x7F000008, WHL_MOT_V = 0x7F000009,
            DX11_AC_CHARGE_W = 0x7F00000A, DX11_V2L_POWER_W = 0x7F00000B, DX11_V2L_ENERGY_KWH = 0x7F00000C,
            DX11_ENGINE_RPM = 0x7F00000D, DX11_PROPULSION_MODE = 0x7F00000E, DX11_BATT_USAGE_MODE = 0x7F00000F,
            DX11_THERM_PRECOND = 0x7F000010, DX11_POWER_LIMIT = 0x7F000011, DX11_TOTAL_CHRG_MIN = 0x7F000012;
    // E335 (Lynk & Co Z20) APVP scalars: charge target SOC feedback & 4-wheel TPMS temperatures (°C).
    static final int DX11_CHARGE_TARGET_FB = 0x7F000015,
            DX11_TIRE_T_FL = 0x7F000016, DX11_TIRE_T_FR = 0x7F000017,
            DX11_TIRE_T_RL = 0x7F000018, DX11_TIRE_T_RR = 0x7F000019;
    private static final int[] POLLED = {RANGE_MODE, DX11_CHARGE_TARGET_FB};
    private static final int[] IDS = {308282803,308282801,CELL_UI_ARRAY,CELL_TEMP_ARRAY,308282837,308282838,308282836,308282129,308282181,306185790,308282947,308282958,306185644,308282795,
            306184675,306184674,306184676,308281832,308282990,306184741,306185030,308282798,
            306185657,306185799,308282952,308282950,306185797,306185645,306184632,306184633,308282806,306185647,308282987,291504192,308282946,308282944,306185807,306185808,306185842,
            308282810,306185663,CELL_U_MAX,CELL_U_MIN,CELL_T_SENSOR,CELL_T_VALUE,SENSOR_COUNT,RANGE_MODE,FULL_RANGE,RATED_REMAIN,SPEED_MS,DX11_DISPLAY_SOC,DX11_ELECTRIC_RANGE,WHL_MOT_A,WHL_MOT_V,
            DX11_AC_CHARGE_W,DX11_V2L_POWER_W,DX11_V2L_ENERGY_KWH,DX11_ENGINE_RPM,DX11_PROPULSION_MODE,DX11_BATT_USAGE_MODE,DX11_THERM_PRECOND,DX11_POWER_LIMIT,DX11_TOTAL_CHRG_MIN,
            CapiHybridSignals.HOLD_SOC,VehicleBatteryReader.RANGE_KM,VehicleBatteryReader.FUEL_RANGE_KM,
            VehicleBatteryReader.FUEL_PERCENT,CapiHybridSignals.FUEL_LITERS,
            VehicleBatteryReader.CABIN_EGY_DISTBN_W,VehicleBatteryReader.BATT_THM_EGY_DISTBN_W,
            DX11_CHARGE_TARGET_FB,DX11_TIRE_T_FL,DX11_TIRE_T_FR,DX11_TIRE_T_RL,DX11_TIRE_T_RR};
    private static final String[] NAMES = {"HvBattUDc","HvBattIDc1","PA_HvBattCellUIInfo_Res","PA_HvBattCellTinfo_Res","HvBattTMax","HvBattTMin","HvBattTAvg","VehBattUSysU","BattSocRaw","DcDcActvd","IDcDcActHiSide","IDcDcActLoSideIDcDcActLoSide","DCChrgSt","DCChaPwrAct",
            "HvCabinThermPwrCns","HvBattThermPwrCns","HvConvPwrAct","IsgIDc","IsgUDc","TotDrvPwrAct","BattCpEstimdRaw","HvBattCap",
            "HvSysRlyStsHvSysRlySts","OnBdChrgrSt","OnBdChrgrUAct","OnBdChrgrIAct","OnBdChrgrHndlSts1","DCChrgnHndlSts","ChrgLidAcSts","ChrgLidDCorAcDcSts","TotSingleChrgEgy","HvBattChrgnTiEstimd","RemnTiOfDrvChrg","PrpsnHvBattUsgOfChrgTarSOC","DchaUAct","DchaIAct","DischrgPwrExceedWarn","DischrgPwrExceedFlt","HvBattFullChrgCaution",
            // pack SOC: VHAL only pushes its SOC on change, so after a restart while parked it stayed "--"; APVP sends it on subscribe
            "HvBattSoc",
            // number of the highest cell, so the schematic names the BMS's own max instead of guessing among equal samples
            "HvBattVoltMaxSerlNr","CellUMax","CellUMin",
            // per-sensor cell temperature as two plain signals (build 244520 has no PA_HvBattCellTinfo_Res struct)
            "HvBattCellTInfoHvBattTSnsrNr","HvBattCellTInfoHvBattSnsrT",
            "HvBattCellTNr","ShowTypOfDTESet","DstEstimdToEmptyForTarSoc1","DstEstimdToEmptyForDrvgElecPred","VehSpdLgtA","DispHvBattLvlOfChrg","DstEstimdToEmptyForDrvgElec","WhlMotSysIdc","WhlMotSysUdc",
            "ACChaPwrAct","DchaPwrAct","DchaEgyAct","EngNSafeEngN","DispOfPrpsnMod","PrpsnHvBattUsgModAct","HvBattSupChrgThermSts","HvBattLimnIndcn","TotChrgDischTime",
            "PrpsnHvBattUsgOfChrgTarSOC","TotDstToEmptyDstToEmpty","DstToEmptyIndcdDstToEmpty",
            "PercOfFuLvlIndcn","FuLvlIndcdFuLvlValFromFuTbl",
            "AcEgyDistbn","ThmEgyDistbn",
            "BookChrgnTarValFb","LeFrntTireMsgT","RiFrntTireMsgT","LeReTireMsgT","RiReTireMsgT"};
    private static final String CELL_TEMP_STRUCT = "PA_HvBattCellTinfo_Res";

    // Canonical app keys only. The APVP service always receives the name and the ID from its own DX11 table.
    // Bounds are acceptance limits in the app's display units, not specifications for any battery variant.
    private enum Dx11Scalar {
        PACK_V(VehicleBatteryReader.BATT_VOLTAGE_V, 1, 1000),
        PACK_A(VehicleBatteryReader.BATT_CURRENT_A, -1000, 1000),
        PACK_AH(VehicleBatteryReader.HV_BATT_CAP, 1, 1000),
        LV_V(VehicleBatteryReader.LV_BATTERY_V, 1, 24),
        DCDC_ACTIVE(VehicleBatteryReader.DCDC_ACTIVE, 0, 1),
        DCDC_HIGH_A(VehicleBatteryReader.DCDC_HI_A, 0, 50),
        DCDC_LOW_A(VehicleBatteryReader.DCDC_LO_A, 0, 300),
        DCDC_W(VehicleBatteryReader.DCDC_W, 0, 10000),
        DC_STATE(VehicleBatteryReader.DC_CHARGE_STATE, 0, 13),
        DC_KW(VehicleBatteryReader.DC_CHARGE_KW, 0, 400),
        CABIN_W(VehicleBatteryReader.CABIN_THERM_W, 0, 40000),
        BATTERY_THERM_W(VehicleBatteryReader.BATT_THERM_W, 0, 40000),
        ISG_A(VehicleBatteryReader.ISG_CURRENT_A, -1000, 1000),
        ISG_V(VehicleBatteryReader.ISG_VOLTAGE_V, 0, 1000),
        WHL_MOT_A(ApvpBatteryStream.WHL_MOT_A, -1000, 1000),
        WHL_MOT_V(ApvpBatteryStream.WHL_MOT_V, 0, 1000),
        TOT_DRIVE_PWR(VehicleBatteryReader.TOT_DRIVE_PWR, -1_000_000, 1_000_000),
        HV_RELAY(306185657, 0, 3),
        OBC_STATE(306185799, 0, 12),
        OBC_V(308282952, 0, 1000),
        OBC_A(308282950, 0, 200),
        AC_PLUG(306185797, 0, 10),
        DC_PLUG(306185645, 0, 5),
        AC_LID(306184632, 1, 2),
        DC_LID(306184633, 1, 2),
        SESSION_KWH(308282806, 0, 200),
        CHARGE_MINUTES(306185647, 0, 2046), // 2047 (0x7ff) while disconnected
        DISCHARGE_V(308282946, 0, 1000),
        DISCHARGE_A(308282944, 0, 200),
        RANGE_MODE(ApvpBatteryStream.RANGE_MODE, 1, 2),
        FULL_RANGE(ApvpBatteryStream.FULL_RANGE, 1, 2000),
        SPEED_MS(ApvpBatteryStream.SPEED_MS, -100, 100),
        DISPLAY_SOC(DX11_DISPLAY_SOC, 0, 100),
        ELECTRIC_RANGE(DX11_ELECTRIC_RANGE, 0, 1500),
        AC_CHARGE_W(DX11_AC_CHARGE_W, 0, 50000),
        V2L_POWER_W(DX11_V2L_POWER_W, 0, 50000),
        V2L_ENERGY_KWH(DX11_V2L_ENERGY_KWH, 0, 200),
        ENGINE_RPM(DX11_ENGINE_RPM, 0, 10000),
        PROPULSION_MODE(DX11_PROPULSION_MODE, 0, 20),
        BATT_USAGE_MODE(DX11_BATT_USAGE_MODE, 0, 7),
        THERM_PRECOND(DX11_THERM_PRECOND, 0, 5),
        POWER_LIMIT(DX11_POWER_LIMIT, 0, 10),
        TOTAL_CHRG_MIN(DX11_TOTAL_CHRG_MIN, 0, 100000),
        CHARGE_TARGET_FB(DX11_CHARGE_TARGET_FB, 1, 100),
        TIRE_T_FL(DX11_TIRE_T_FL, -40, 150),
        TIRE_T_FR(DX11_TIRE_T_FR, -40, 150),
        TIRE_T_RL(DX11_TIRE_T_RL, -40, 150),
        TIRE_T_RR(DX11_TIRE_T_RR, -40, 150);

        final int key;
        final double minimum, maximum;

        Dx11Scalar(int key, double minimum, double maximum) {
            this.key = key;
            this.minimum = minimum;
            this.maximum = maximum;
        }
    }

    private static final Map<Integer, Dx11Scalar> DX11_SCALARS = new LinkedHashMap<>();
    private static final Map<Integer, String> DX11_NAMES;
    static {
        for (Dx11Scalar signal : Dx11Scalar.values()) DX11_SCALARS.put(signal.key, signal);
        Map<Integer, String> names = new LinkedHashMap<>();
        for (int i = 0; i < IDS.length; i++) {
            if (DX11_SCALARS.containsKey(IDS[i])) names.put(IDS[i], NAMES[i]);
        }
        DX11_NAMES = Collections.unmodifiableMap(names);
    }

    static Map<Integer, String> lynk08SignalNames() { return DX11_NAMES; }

    static boolean lynk08ScalarSupported(int key) { return DX11_SCALARS.containsKey(key); }

    static boolean isDx11HybridOnlyApvp(int key) {
        return key == DX11_ENGINE_RPM || key == DX11_PROPULSION_MODE || key == DX11_BATT_USAGE_MODE
                || key == VehicleBatteryReader.ISG_CURRENT_A || key == VehicleBatteryReader.ISG_VOLTAGE_V;
    }

    static boolean isApvpTireTemp(int key) {
        return key >= DX11_TIRE_T_FL && key <= DX11_TIRE_T_RR;
    }

    static boolean isZ20OnlyApvp(int key) {
        return key == FULL_RANGE || key == DX11_CHARGE_TARGET_FB || isApvpTireTemp(key);
    }

    static boolean lynk08ValueValid(int key, double value) {
        Dx11Scalar signal = DX11_SCALARS.get(key);
        if (signal == null || !Double.isFinite(value) || value < signal.minimum || value > signal.maximum) return false;
        // APVP type 0x00400000 is Int32/Enum. DX11 integer/enum app keys also enforce whole numbers.
        boolean wholeNumber = (key & 0x00ff0000) == 0x00400000 || key == DX11_ELECTRIC_RANGE || key == RANGE_MODE
                || key == FULL_RANGE || key == DX11_AC_CHARGE_W || key == DX11_V2L_POWER_W || key == DX11_PROPULSION_MODE
                || key == DX11_BATT_USAGE_MODE || key == DX11_THERM_PRECOND || key == DX11_POWER_LIMIT
                || key == DX11_TOTAL_CHRG_MIN || (key >= DX11_TIRE_T_FL && key <= DX11_TIRE_T_RR);
        return !wholeNumber || value == Math.rint(value);
    }

    /** What is actually sent: the car's id and spelling per {@link #IDS} index; null name = not subscribed. */
    static final class Plan {
        final int[] ids = new int[IDS.length];
        final String[] names = new String[IDS.length];
        final List<String> missing = new ArrayList<>();
        int resolved;
        final boolean dx11, capiHybrid, e371;

        Plan(boolean dx11, boolean capiHybrid) { this(dx11, capiHybrid, false); }
        Plan(boolean dx11, boolean capiHybrid, boolean e371) {
            this.dx11 = dx11; this.capiHybrid = capiHybrid; this.e371 = e371;
        }
    }
    /** The hardcoded table (fw 1.2/1.3 era); used when the car's signal_config.json cannot be read. */
    static final Plan BUILT_IN = plan(null);

    private static boolean plainCellTemp(int index) { return IDS[index] == CELL_T_SENSOR || IDS[index] == CELL_T_VALUE; }

    private static boolean tableOnly(int index) { return IDS[index] >= SENSOR_COUNT; }

    /**
     * Resolves every signal by name in the car's table. Signals the car does not list are left out instead of
     * guessed. The plain cell-temperature pair is only used when the struct is absent; with no table the
     * built-in ids and names are sent unchanged (the old behaviour).
     */
    static Plan plan(Map<String, Integer> table) {
        return plan(table, false);
    }

    static Plan plan(Map<String, Integer> table, boolean dx11) {
        return plan(table, dx11, false);
    }

    static Plan plan(Map<String, Integer> table, boolean dx11, boolean capiHybrid) {
        return plan(table, dx11, capiHybrid, false);
    }

    /** Source-isolated APVP plan for 800 V E371-A2 (never falls back to E245 IDs or legacy HvBattUDc/HvBattIDc1). */
    static Plan planE371(Map<String, Integer> table) {
        return plan(table, false, false, true);
    }

    private static boolean e371Skipped(int id) {
        return id == VehicleBatteryReader.ISG_CURRENT_A || id == VehicleBatteryReader.ISG_VOLTAGE_V
                || id == VehicleBatteryReader.CABIN_THERM_W || id == VehicleBatteryReader.BATT_THERM_W
                || id == VehicleBatteryReader.CABIN_EGY_DISTBN_W || id == VehicleBatteryReader.BATT_THM_EGY_DISTBN_W
                || id == CELL_T_SENSOR || id == CELL_T_VALUE
                || id == 306185663 // HvBattVoltMaxSerlNr is pack index 1, not the cell number (CAN CellUMaxId is)
                || id == 291504192 // PrpsnHvBattUsgOfChrgTarSOC stays 0; BookChrgnTarValFb carries target SOC
                || id == VehicleBatteryReader.RANGE_KM || id == VehicleBatteryReader.FUEL_RANGE_KM
                || id == VehicleBatteryReader.FUEL_PERCENT || id == CapiHybridSignals.FUEL_LITERS
                || id == CapiHybridSignals.HOLD_SOC;
    }

    private static String e371WantedName(Map<String, Integer> table, int id, String fallback) {
        switch (id) {
            case VehicleBatteryReader.BATT_VOLTAGE_V: return "HvBattUDc800";
            case VehicleBatteryReader.BATT_CURRENT_A: return "HvBattDCDispCurrNew";
            case WHL_MOT_V: return "WhlMotSysUDc900";
            case WHL_MOT_A: return "WhlMotSysIDc900";
            case CELL_TEMP_ARRAY: return "PA_HvBattCellTInfo32960_Res";
            case DX11_ELECTRIC_RANGE: return "DstEstimdToEmptyForDrvgElecPredTyp2";
            case CELL_UI_ARRAY:
                return ApvpSignalConfig.carName(table, "PA_HvBattCellUIInfo_Res") != null
                        ? "PA_HvBattCellUIInfo_Res" : "PA_HvBattCellUIInfo32960_Res";
            default: return fallback;
        }
    }

    static Plan plan(Map<String, Integer> table, boolean dx11, boolean capiHybrid, boolean e371) {
        if ((capiHybrid || e371) && table == null) table = Collections.emptyMap(); // no guessed E245 IDs
        Plan plan = new Plan(dx11, capiHybrid, e371);
        boolean plainTemps = !e371 && table != null && !table.containsKey(CELL_TEMP_STRUCT);
        boolean egyDistbn = !dx11 && !e371 && (capiHybrid || VehicleProfile.usesEnergyDistributionThermalLoads());
        for (int i = 0; i < IDS.length; i++) {
            if (e371 && e371Skipped(IDS[i])) continue;
            if ((IDS[i] == VehicleBatteryReader.CABIN_EGY_DISTBN_W || IDS[i] == VehicleBatteryReader.BATT_THM_EGY_DISTBN_W)
                    && !egyDistbn) continue;
            if ((IDS[i] == VehicleBatteryReader.CABIN_THERM_W || IDS[i] == VehicleBatteryReader.BATT_THERM_W)
                    && egyDistbn) continue;
            if (!capiHybrid && IDS[i] == CapiHybridSignals.HOLD_SOC) continue;
            if (CapiHybridSignals.nativeFuelKey(IDS[i])
                    && (!capiHybrid || !VehicleProfile.hasApvpHybridFuelReadings())) continue;
            if (capiHybrid && !CapiHybridSignals.supported(IDS[i])) continue;
            if (dx11) {
                if (!lynk08ScalarSupported(IDS[i]) || table == null) continue;
                if (VehicleProfile.usesLynk08Signals()) {
                    if (!VehicleProfile.hasCombustionEngine() && isDx11HybridOnlyApvp(IDS[i])) continue;
                    if (!VehicleProfile.usesApvpTireTemps() && isApvpTireTemp(IDS[i])) continue;
                    if (!VehicleProfile.usesApvpChargeTargetFeedback() && IDS[i] == DX11_CHARGE_TARGET_FB) continue;
                    if (!VehicleProfile.usesDirectRatedRangeSignal() && IDS[i] == FULL_RANGE) continue;
                }
            } else if ((IDS[i] >= DX11_DISPLAY_SOC && IDS[i] <= DX11_TOTAL_CHRG_MIN)
                    || (IDS[i] >= DX11_CHARGE_TARGET_FB && IDS[i] <= DX11_TIRE_T_RR)) {
                boolean allowedCapi = capiHybrid && (IDS[i] == DX11_DISPLAY_SOC || IDS[i] == DX11_ELECTRIC_RANGE
                        || IDS[i] == DX11_ENGINE_RPM);
                boolean allowedE371 = e371 && (IDS[i] == DX11_DISPLAY_SOC || IDS[i] == DX11_ELECTRIC_RANGE
                        || IDS[i] == WHL_MOT_A || IDS[i] == WHL_MOT_V || IDS[i] == DX11_CHARGE_TARGET_FB);
                if (!allowedCapi && !allowedE371) continue;
            }
            if (table == null) {
                if (!plainCellTemp(i) && !tableOnly(i)) { plan.ids[i] = IDS[i]; plan.names[i] = NAMES[i]; plan.resolved++; }
                continue;
            }
            if (plainCellTemp(i) && !plainTemps) continue;
            String wanted = e371 ? e371WantedName(table, IDS[i], NAMES[i])
                    : capiHybrid && IDS[i] == DX11_ELECTRIC_RANGE
                    ? "DstEstimdToEmptyForDrvgElecIndcdDstToEmpty" : NAMES[i];
            String name = dx11 ? wanted : ApvpSignalConfig.carName(table, wanted);
            if (dx11 && !table.containsKey(name)) name = null;
            if (name == null) { plan.missing.add(wanted); continue; }
            plan.ids[i] = table.get(name); plan.names[i] = name; plan.resolved++;
        }
        return plan;
    }

    static Plan resolvePlan() {
        if (VehicleProfile.usesLynk08Signals()) {
            Map<String, Integer> table = ApvpSignalConfig.loadPlatformTable(
                    ApvpSignalConfig.ROOT, VehicleProfile.dx11ApvpTableName());
            return plan(table, true);
        }
        if (!VehicleProfile.usesE245Protocols()) return plan(null, true); // mismatched manual override on DX11
        Map<String, Integer> table = ApvpSignalConfig.load(ApvpSignalConfig.ROOT);
        if (VehicleProfile.readsCapiHybridTelemetry()) return plan(table, false, true);
        if (VehicleProfile.uses800vPackSignals()) return planE371(table);
        if (table == null) { Log.i(TAG, "No APVP signal table; using built-in signal ids"); return BUILT_IN; }
        Plan plan = plan(table);
        if (plan.resolved == 0) { Log.w(TAG, "APVP signal table has none of the battery signals; using built-in ids"); return BUILT_IN; }
        Log.i(TAG, "APVP signals resolved from the car: " + plan.resolved + ", not on this car: " + plan.missing);
        return plan;
    }
    interface Listener {
        void scalar(int id, double value);
        void cells(int[] payload);
        void cellTemps(int[] payload);
        /** One sensor (1..12) from the plain HvBattCellTInfo multiplex, see {@link TempMux}. */
        void cellTemp(int sensor, int tempC);
        void connected(boolean connected);
    }
    private final Listener listener;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "CFBatteryAPVP"); t.setDaemon(true); return t;
    });
    private volatile boolean closed;
    private volatile boolean healthy;
    private volatile long generation;
    private ManagedChannel channel;
    private ClientCall<byte[], byte[]> call;
    private Plan plan;


    ApvpBatteryStream(Listener listener) { this.listener = listener; worker.execute(this::connect); }

    /** Raw byte[] marshaller: the request is hand-encoded and the reply is decoded by {@link #decodeUpdate}. */
    private static final MethodDescriptor.Marshaller<byte[]> RAW = new MethodDescriptor.Marshaller<byte[]>() {
        @Override public InputStream stream(byte[] value) { return new ByteArrayInputStream(value); }
        @Override public byte[] parse(InputStream input) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = input.read(buffer)) != -1;) {
                    if (out.size() + n > MAX_MESSAGE) throw new IllegalArgumentException("APVP message too large");
                    out.write(buffer, 0, n);
                }
                return out.toByteArray();
            } catch (IOException e) { throw new IllegalArgumentException("APVP message unreadable", e); }
        }
    };
    private static final MethodDescriptor<byte[], byte[]> DESCRIPTOR = MethodDescriptor.<byte[], byte[]>newBuilder()
            .setType(MethodDescriptor.MethodType.BIDI_STREAMING).setFullMethodName(METHOD)
            .setRequestMarshaller(RAW).setResponseMarshaller(RAW).build();

    private static final MethodDescriptor<byte[], byte[]> READ = MethodDescriptor.<byte[], byte[]>newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY).setFullMethodName(READ_METHOD)
            .setRequestMarshaller(RAW).setResponseMarshaller(RAW).build();

    /** SignalIdentify {value = id, name}. */
    static byte[] identify(int id, String name) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        varint(out, 8); varint(out, id); field(out, 2, name.getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    /** Reads the {@link #POLLED} signals once (readSignal) and again every {@link #POLL_S} s while this connection lives. */
    private void poll(long attempt, Plan active) {
        ManagedChannel ch;
        synchronized (this) {
            if (!current(attempt, active)) return;
            ch = channel;
        }
        if (BackgroundMonitor.shouldPollRangeMode(BackgroundMonitor.isUiVisible())) {
            for (int key : POLLED) for (int i = 0; i < IDS.length; i++) {
                if (IDS[i] != key || active.names[i] == null || ch == null) continue;
                try {
                    byte[] reply = ClientCalls.blockingUnaryCall(ch, READ, CallOptions.DEFAULT.withDeadlineAfter(3, TimeUnit.SECONDS),
                            identify(active.ids[i], active.names[i]));
                    synchronized (this) {
                        if (!current(attempt, active)) return;
                        decodeSignal(reply, active, listener, null);
                    }
                } catch (RuntimeException e) { Log.d(TAG, "APVP read of " + active.names[i] + " failed: " + e.getMessage()); }
            }
        }
        synchronized (this) {
            long delayS = BackgroundMonitor.isUiVisible() ? POLL_S : POLL_S * 2;
            if (current(attempt, active)) worker.schedule(() -> poll(attempt, active), delayS, TimeUnit.SECONDS);
        }
    }

    private boolean current(long attempt, Plan active) {
        if (closed || attempt != generation) return false;
        return active.dx11 ? VehicleProfile.usesLynk08Signals() : VehicleProfile.usesE245Protocols();
    }

    private synchronized void connect() {
        if (closed) return;
        final long attempt = ++generation;
        try {
            releaseTransport();
            if (plan == null) plan = resolvePlan();
            final Plan active = plan;
            if (active.resolved == 0) {
                listener.connected(false);
                return;
            }
            final TempMux mux = new TempMux(); // per connection: the server's initial values restart it
            channel = OkHttpChannelBuilder.forAddress(HOST, PORT).usePlaintext().build();
            call = channel.newCall(DESCRIPTOR, CallOptions.DEFAULT);
            StreamObserver<byte[]> response = new StreamObserver<byte[]>() {
                @Override public void onNext(byte[] value) {
                    synchronized (ApvpBatteryStream.this) {
                        if (!current(attempt, active)) return;
                        try {
                            decodeUpdate(value, active, mux, listener);
                            if (!healthy) { healthy = true; listener.connected(true); Log.i(TAG, "APVP battery subscription receiving"); }
                        } catch (RuntimeException e) { Log.w(TAG, "Rejected malformed APVP battery payload", e); }
                    }
                }
                @Override public void onError(Throwable t) { dropped(attempt); }
                @Override public void onCompleted() { dropped(attempt); }
            };
            StreamObserver<byte[]> request = ClientCalls.asyncBidiStreamingCall(call, response);
            request.onNext(subscription(active));
            worker.schedule(() -> poll(attempt, active), 2, TimeUnit.SECONDS);
        } catch (Exception e) {
            healthy = false; listener.connected(false);
            Log.w(TAG, "APVP battery connection unavailable", e);
            if (!closed) worker.schedule(this::connect, 5, TimeUnit.SECONDS);
        }
    }

    private synchronized void dropped(long attempt) {
        if (closed || attempt != generation) return;
        generation++;
        healthy = false; listener.connected(false);
        Log.w(TAG, "APVP battery subscription disconnected");
        worker.schedule(this::connect, 5, TimeUnit.SECONDS);
    }

    static byte[] subscription() { return subscription(BUILT_IN); }

    static byte[] subscription(Plan plan) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        // ListenerRequest: mode=0 (selected IDs), repeated SignalIdentify at field 2.
        for(int i=0;i<IDS.length;i++) {
            if(plan.names[i]==null) continue;
            ByteArrayOutputStream id=new ByteArrayOutputStream();
            varint(id,8); varint(id,plan.ids[i]); field(id,2,plan.names[i].getBytes(StandardCharsets.UTF_8));
            field(out,2,id.toByteArray());
        }
        return out.toByteArray();
    }

    private static void varint(ByteArrayOutputStream out,long value) {
        do {int b=(int)(value&127);value>>>=7;out.write(b|(value!=0?128:0));}while(value!=0);
    }
    private static void field(ByteArrayOutputStream out,int tag,byte[] value) {
        varint(out,tag*8+2);varint(out,value.length);out.write(value,0,value.length);
    }

    static void decodeUpdate(byte[] raw,Listener listener) { decodeUpdate(raw,BUILT_IN,listener); }

    static void decodeUpdate(byte[] raw,Plan plan,Listener listener) { decodeUpdate(raw,plan,new TempMux(),listener); }

    static void decodeUpdate(byte[] raw,Plan plan,TempMux mux,Listener listener) {
        // Transfer stream: repeated update at field 1, repeated Signal at update field 3.
        for(Field update:fields(raw)) if(update.tag==1 && update.bytes!=null) {
            double[] pair={Double.NaN,Double.NaN};
            for(Field signal:fields(update.bytes)) if(signal.tag==3 && signal.bytes!=null)
                decodeSignal(signal.bytes,plan,listener,pair);
            int[] temp=mux.accept(pair);
            if(temp!=null) listener.cellTemp(temp[0],temp[1]);
        }
    }

    /**
     * HvBattCellTInfo is one multiplexed BECM frame: the sensor number cycles 1..12 (~10 updates/s) and the
     * temperature belongs to the number in the same frame. The transfer server only sends a signal when its value
     * changes (sniffed read-only on build 244520, 2026-11-20: 1790 sensor-number updates in 180 s, the temperature
     * once, at subscribe), so an update without a temperature means "unchanged": the sensor takes the last one.
     * A temperature with no number belongs to the unchanged current sensor. Nothing is emitted before both are known.
     */
    static final class TempMux {
        private double sensor=Double.NaN, temp=Double.NaN;
        int[] accept(double[] pair) {
            boolean any=!Double.isNaN(pair[0]) || !Double.isNaN(pair[1]);
            if(!Double.isNaN(pair[0])) sensor=pair[0];
            if(!Double.isNaN(pair[1])) temp=pair[1];
            return any?cellTempPair(new double[]{sensor,temp}):null;
        }
        void reset() { sensor=Double.NaN; temp=Double.NaN; }
    }

    /** {sensor 1..MAX_SENSORS, degC -40..120} from an integral sensor number and temperature, else null. */
    static int[] cellTempPair(double[] pair) {
        double sensor=pair[0],temp=pair[1];
        if(!Double.isFinite(sensor) || !Double.isFinite(temp) || sensor!=Math.rint(sensor)) return null;
        if(sensor<1 || sensor>VehicleProfile.MAX_SENSORS || temp<-40 || temp>120) return null;
        return new int[]{(int)sensor,(int)Math.round(temp)};
    }

    static void decodeSignal(byte[] raw,Listener listener) { decodeSignal(raw,BUILT_IN,listener,null); }

    static void decodeSignal(byte[] raw,Plan plan,Listener listener,double[] pair) {
        int id=0;String name="";byte[] floats=null,bytes=null;Long integer=null,varint=null;
        for(Field f:fields(raw)) {
            if(f.tag==1 && f.bytes!=null) {
                for(Field ident:fields(f.bytes)) {
                    if(ident.tag==1) id=(int)ident.number;
                    if(ident.tag==2 && ident.bytes!=null) name=new String(ident.bytes,StandardCharsets.UTF_8);
                }
            }
            // Integer signals arrive as field 3 = a zigzag (sint32) varint in a byte string (captured 2026-09-17 on port 40005: DCChrgSt [00],
            // DcDcActvd [02] = 1, HvCabinThermPwrCns [80 0a] = 640 W; while DC charging on 2026-09-29 DCChrgSt [04] = 2 Charging and
            // DCChrgnHndlSts [06] = 3 ConnectedWithPower, which the EVCC export's enums only fit zigzag-decoded).
            else if(f.tag==3 && f.bytes!=null) integer=zigzag(bytesVarint(f.bytes));
            else if(f.tag==5) floats=f.bytes;
            else if(f.tag==7) bytes=f.bytes;
            else if(f.bytes==null && varint==null) varint=f.number;
        }
        // Match by signal name: firmware 1.3 replies with shifted ids for new subscriptions (asked 308282803 for
        // HvBattUDc, got 308282804; cell arrays +16; sniffed 2026-11-10). The id is only the fallback for a nameless reply.
        // Replies are reported under the app's own id (IDS), whatever id this firmware uses.
        int index=-1;for(int i=0;i<IDS.length;i++) {
            if(plan.names[i]==null) continue;
            if (plan.dx11) {
                // A name/ID disagreement can identify a different property on another revision of DX11.
                if (name.isEmpty() ? id == plan.ids[i] : name.equals(plan.names[i]) && (id == 0 || id == plan.ids[i])) index = i;
            } else if (name.isEmpty() ? id == plan.ids[i]
                    : name.equals(plan.names[i]) || (!plan.capiHybrid && !plan.e371 && name.equals(NAMES[i]))) {
                // CAPI hybrids and E371-A2 must never fall back to legacy NAMES[i] (e.g. halved HvBattUDc / dead HvBattIDc1).
                index = i;
            }
        }
        if(index<0) return;
        id=IDS[index];
        boolean struct=id==CELL_UI_ARRAY || id==CELL_TEMP_ARRAY;
        Double scalar=null;
        if(!struct && floats!=null && floats.length==4) {
            float value=ByteBuffer.wrap(floats).order(ByteOrder.LITTLE_ENDIAN).getFloat();
            if(plan.dx11 || Float.isFinite(value)) scalar=(double)value;
        } else if(!struct && floats==null) {
            Long value=integer!=null?integer:varint;
            if(value!=null) scalar=(double)value;
        }
        if(scalar!=null) {
            if(id==CELL_T_SENSOR || id==CELL_T_VALUE) { if(pair!=null) pair[id==CELL_T_SENSOR?0:1]=scalar; }
            else listener.scalar(id, plan.dx11 && !lynk08ValueValid(id, scalar) ? Double.NaN : scalar);
        }
        if(struct && bytes!=null) {
            int expectedLen = id == CELL_UI_ARRAY
                    ? (plan.e371 && "PA_HvBattCellUIInfo32960_Res".equals(plan.names[index]) ? 32 : 24)
                    : (plan.e371 ? 16 : 6);
            int[] data=structData(bytes,expectedLen);
            if(data==null) return;
            if(id==CELL_UI_ARRAY) listener.cells(data); else listener.cellTemps(data);
        }
    }

    /** The varint filling a byte string; null when empty, unterminated or followed by extra bytes. */
    static Long bytesVarint(byte[] b) {
        if(b.length==0) return null;
        int[] pos={0};
        try { long value=readVarint(b,pos); return pos[0]==b.length?value:null; }
        catch(IllegalArgumentException e) { return null; }
    }

    static Long zigzag(Long v) { return v == null ? null : (v >>> 1) ^ -(v & 1); }

    /** PAUInt8ArrayFuncTypeN: int32 availability, uint8 data[N] (packed or padded to int32), int32 format, int32 status; null unless all three flags are 0. */
    static int[] structData(byte[] bytes,int length) {
        int padded=(length+3)&~3;
        if(bytes.length!=length+12 && bytes.length!=padded+12) return null;
        ByteBuffer struct=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if(struct.getInt(0)!=0 || struct.getInt(bytes.length-8)!=0 || struct.getInt(bytes.length-4)!=0) return null;
        int[] data=new int[length];for(int i=0;i<length;i++)data[i]=bytes[4+i]&255;
        return data;
    }

    static final class Field { int tag; long number; byte[] bytes; }
    static long readVarint(byte[] b,int[] pos) {
        long n=0;for(int shift=0;shift<64;shift+=7) {
            if(pos[0]>=b.length)throw new IllegalArgumentException("Truncated varint");
            int v=b[pos[0]++]&255;n|=(long)(v&127)<<shift;if((v&128)==0)return n;
        }throw new IllegalArgumentException("Invalid varint");
    }
    static List<Field> fields(byte[] b) {
        if(b.length>65536)throw new IllegalArgumentException("Oversized message");
        ArrayList<Field> out=new ArrayList<>();int[] pos={0};
        while(pos[0]<b.length) {
            long key=readVarint(b,pos);Field f=new Field();f.tag=(int)(key>>>3);int wire=(int)(key&7);
            if(f.tag==0)throw new IllegalArgumentException("Invalid field");
            if(wire==0)f.number=readVarint(b,pos);
            else if(wire==1 || wire==2 || wire==5) {
                long len=wire==2?readVarint(b,pos):wire==1?8:4;
                if(len<0 || len>b.length-pos[0])throw new IllegalArgumentException("Truncated field");
                f.bytes=new byte[(int)len];System.arraycopy(b,pos[0],f.bytes,0,(int)len);pos[0]+=(int)len;
            } else throw new IllegalArgumentException("Unsupported field");
            out.add(f);
        }return out;
    }


    private void releaseTransport() {
        if (call != null) try { call.cancel("Battery reader closed", null); } catch (Exception ignored) { }
        if (channel != null) try { channel.shutdownNow(); } catch (Exception ignored) { }
        call = null; channel = null;
    }
    @Override public synchronized void close() { closed = true; generation++; worker.shutdownNow(); releaseTransport(); }
}
