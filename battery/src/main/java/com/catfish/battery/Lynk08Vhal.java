package com.catfish.battery;

import android.content.Context;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/**
 * Verified read-only VHAL numeric properties on the DX11 (Lynk & Co 08 EM-P).
 * Keeps RANGE_REMAINING (combined EV + fuel range) strictly separate from pure electric range (ELECTRIC_RANGE).
 */
final class Lynk08Vhal {
    // Core EV / pack / charging VHAL IDs (area 0)
    static final int DISPLAY_PERCENT = 559969079;
    static final int CLUSTER_PERCENT = 559972461;
    static final int Z20_CLUSTER_PERCENT = 559972446;      // 0x2160805e DispHvBattLvlOfChrg on E335 (Lynk & Co Z20)
    static final int ELECTRIC_RANGE = 559969024;
    static final int CHARGING_RANGE_ID = 559969080;        // 0x21607338 TYPE_CHARGING_ENDURANCE_MILEAGE (km at target SOC)
    static final int CHARGE_TARGET_SOC = 559968916;
    static final int CHARGE_STATE = 557872045, CONNECTOR_STATE = 557871791;
    static final int CAPACITY_WH = 291504390;

    // Hybrid, range, drive & safety VHAL IDs (area 0)
    static final int FUEL_RANGE_ID = 559969023;            // 0x216072ff SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL (km)
    static final int COMBINED_RANGE_ID = 291504904;        // 0x11600308 RANGE_REMAINING (EV + fuel km)
    static final int FUEL_PERCENT_ID = 559969084;          // 0x2160733c TYPE_FUEL_PERCENTAGE (%)
    static final int HYBRID_HOLD_SOC_ID = 559968667;       // 0x2160719b HYBRID_FUNC_BATTERY_SOC (%)
    static final int HYBRID_BATTERY_MODE_ID = 557872611;   // 0x214075e3 HYBRID_FUNC_BATTERY_MODE
    static final int REGEN_LEVEL_ID = 557871112;           // 0x21407008 SETTING_FUNC_ENERGY_REGENERATION
    static final int DRIVE_MODE_ID = 557871372;            // 0x2140710c DRIVE_MODE_SELECT
    static final int ENGINE_MILEAGE_ID = 559969718;        // 0x216075b6 TYPE_ADDITIONAL_ENDURANCE_ENGINE_MILEAGE (km)
    static final int FUEL_SAVED_ID = 559969824;            // 0x21607620 TRIP_ESTIMATED_FUEL_SAVING_FOR_TOTAL_MILEAGE (L)
    static final int CABIN_TEMP_ID = 559969570;            // 0x21607522 CABIN_TEMPERATURE (°C)
    static final int AMBIENT_TEMP_ID = 559969571;          // 0x21607523 AMBIENT_TEMPERATURE (°C)
    static final int THERMAL_RUNAWAY_ID = 557872523;       // 0x2140758b BATTERY_THERMAL_RUNAWAY
    static final int BATTERY_WARNING_ID = 557872608;       // 0x214075e0 CHARGE_FUNC_BATTERY_WARNING_COLOR
    static final int CHARGE_PLUG_TYPE_ID = 557871790;      // 0x214072ae CHARGE_FUNC_CHARGING_PLUG_TYPE
    static final int CHARGE_MAX_CURRENT_ID = 559968921;    // 0x21607299 CHARGE_FUNC_CHARGING_CURRENT_MAX (A)
    static final int MAINTENANCE_KM_ID = 559969075;        // 0x21607333 TYPE_MAINTENANCE_MILEAGE (km)
    static final int MAINTENANCE_DAYS_ID = 559969076;      // 0x21607334 TYPE_MAINTENANCE_TIME (days)

    // Car energy-flow distribution percentages (area 0, sum ~100 %)
    static final int ENERGY_DRIVING_ID = 559969560;        // 0x21607518 TRIP_ED_DRIVING_ENERGY_FLOW (%)
    static final int ENERGY_CLIMATE_ID = 559969561;        // 0x21607519 TRIP_ED_CLIMATE_ENERGY_FLOW (%)
    static final int ENERGY_BATTERY_ID = 559969562;        // 0x2160751a TRIP_ED_BATTERY_ENERGY_FLOW (%)
    static final int ENERGY_OTHER_ID = 559969563;          // 0x2160751b TRIP_ED_OTHER_ENERGY_FLOW (%)

    // Car trip computer subtotal (area 1)
    static final int TRIP_AVG_ELC_ID = 610300722;          // 0x24607332 TYPE_AVG_ENERGY_CONSUMPTION (kWh/100km)
    static final int TRIP_AVG_FUEL_ID = 610300719;         // 0x2460732f TYPE_AVG_FUEL_CONSUMPTION (L/100km)
    static final int TRIP_DISTANCE_ID = 610300852;         // 0x246073b4 TRIP_DI_TOTAL_DISTANCE (km)
    static final int TRIP_AVG_SPEED_ID = 610300851;        // 0x246073b3 TRIP_DI_AVG_SPEED (km/h)
    static final int TRIP_DURATION_ID = 608203701;         // 0x244073b5 TRIP_DI_TOTAL_DURATION (s)

    // 4-wheel TPMS (VehicleAreaWheel: FL=1, FR=2, RL=4, RR=8)
    static final int TIRE_PRESSURE_ID = 392168201;         // 0x17600309 TIRE_PRESSURE (bar)
    static final int TIRE_TEMP_ID = 660632695;             // 0x27607477 TIRE_TEMPERATURE (°C)

    // Non-colliding internal app keys for combined range (kept separate from RANGE_KM) and per-wheel TPMS
    static final int KEY_COMBINED_RANGE = 0x7F020001;
    static final int KEY_TIRE_P_FL = 0x7F020002;
    static final int KEY_TIRE_P_FR = 0x7F020003;
    static final int KEY_TIRE_P_RL = 0x7F020004;
    static final int KEY_TIRE_P_RR = 0x7F020005;
    static final int KEY_TIRE_T_FL = 0x7F020006;
    static final int KEY_TIRE_T_FR = 0x7F020007;
    static final int KEY_TIRE_T_RL = 0x7F020008;
    static final int KEY_TIRE_T_RR = 0x7F020009;

    enum Signal {
        DISPLAY(DISPLAY_PERCENT, "TYPE_EV_BATTERY_PERCENTAGE", 0, 100),
        CLUSTER(CLUSTER_PERCENT, "DispHvBattLvlOfChrg", 0, 100),
        Z20_CLUSTER(Z20_CLUSTER_PERCENT, "DispHvBattLvlOfChrg", 0, 100),
        RANGE(ELECTRIC_RANGE, "SENSOR_TYPE_ENDURANCE_MILEAGE_EV", 0, 1500),
        CHARGING_RANGE(CHARGING_RANGE_ID, "TYPE_CHARGING_ENDURANCE_MILEAGE", 1, 2000),
        CAPACITY(CAPACITY_WH, "INFO_EV_BATTERY_CAPACITY", 1000, 300000),
        CHARGE_TARGET(CHARGE_TARGET_SOC, "CHARGE_FUNC_CHARGING_SOC", 1, 100),
        CHARGING(CHARGE_STATE, "CHARGE_FUNC_CHARGING_DISCHARGING_STATE", 0, 31, true),
        CONNECTOR(CONNECTOR_STATE, "CHARGE_FUNC_CHARGING_PLUG_STATE", 0, 31, true),
        GEAR(CarSignals.CURRENT_GEAR, "CURRENT_GEAR", 1, 8, true),
        SPEED(CarSignals.PERF_VEHICLE_SPEED, "PERF_VEHICLE_SPEED", -100, 100),
        ODOMETER(CarSignals.PERF_ODOMETER, "PERF_ODOMETER", 0, 2_000_000),

        FUEL_RANGE(FUEL_RANGE_ID, "SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL", 0, 2000),
        COMBINED_RANGE(KEY_COMBINED_RANGE, COMBINED_RANGE_ID, 0, "RANGE_REMAINING", 0, 3000, false),
        FUEL_PERCENT(FUEL_PERCENT_ID, "TYPE_FUEL_PERCENTAGE", 0, 100),
        HYBRID_HOLD_SOC(HYBRID_HOLD_SOC_ID, "HYBRID_FUNC_BATTERY_SOC", 0, 100),
        HYBRID_BATTERY_MODE(HYBRID_BATTERY_MODE_ID, "HYBRID_FUNC_BATTERY_MODE", 0, 10, true),
        REGEN_LEVEL(REGEN_LEVEL_ID, "SETTING_FUNC_ENERGY_REGENERATION", 0, 10, true),
        DRIVE_MODE(DRIVE_MODE_ID, "DRIVE_MODE_SELECT", 0, 255, true),
        ENGINE_MILEAGE(ENGINE_MILEAGE_ID, "TYPE_ADDITIONAL_ENDURANCE_ENGINE_MILEAGE", 0, 2_000_000),
        FUEL_SAVED(FUEL_SAVED_ID, "TRIP_ESTIMATED_FUEL_SAVING_FOR_TOTAL_MILEAGE", 0, 1_000_000),

        TRIP_AVG_ELC(TRIP_AVG_ELC_ID, TRIP_AVG_ELC_ID, 1, "TYPE_AVG_ENERGY_CONSUMPTION", 0, 200, false),
        TRIP_AVG_FUEL(TRIP_AVG_FUEL_ID, TRIP_AVG_FUEL_ID, 1, "TYPE_AVG_FUEL_CONSUMPTION", 0, 100, false),
        TRIP_DISTANCE(TRIP_DISTANCE_ID, TRIP_DISTANCE_ID, 1, "TRIP_DI_TOTAL_DISTANCE", 0, 1_000_000, false),
        TRIP_AVG_SPEED(TRIP_AVG_SPEED_ID, TRIP_AVG_SPEED_ID, 1, "TRIP_DI_AVG_SPEED", 0, 300, false),
        TRIP_DURATION(TRIP_DURATION_ID, TRIP_DURATION_ID, 1, "TRIP_DI_TOTAL_DURATION", 0, 100_000_000, true),

        ENERGY_DRIVING(ENERGY_DRIVING_ID, "TRIP_ED_DRIVING_ENERGY_FLOW", 0, 100),
        ENERGY_CLIMATE(ENERGY_CLIMATE_ID, "TRIP_ED_CLIMATE_ENERGY_FLOW", 0, 100),
        ENERGY_BATTERY(ENERGY_BATTERY_ID, "TRIP_ED_BATTERY_ENERGY_FLOW", 0, 100),
        ENERGY_OTHER(ENERGY_OTHER_ID, "TRIP_ED_OTHER_ENERGY_FLOW", 0, 100),

        CABIN_TEMP(CABIN_TEMP_ID, "CABIN_TEMPERATURE", -50, 100),
        AMBIENT_TEMP(AMBIENT_TEMP_ID, "AMBIENT_TEMPERATURE", -50, 100),
        THERMAL_RUNAWAY(THERMAL_RUNAWAY_ID, "BATTERY_THERMAL_RUNAWAY", 0, 10, true),
        BATTERY_WARNING(BATTERY_WARNING_ID, "CHARGE_FUNC_BATTERY_WARNING_COLOR", 0, 10, true),
        CHARGE_PLUG_TYPE(CHARGE_PLUG_TYPE_ID, "CHARGE_FUNC_CHARGING_PLUG_TYPE", 0, 10, true),
        CHARGE_MAX_CURRENT(CHARGE_MAX_CURRENT_ID, "CHARGE_FUNC_CHARGING_CURRENT_MAX", 0, 200),
        MAINTENANCE_KM(MAINTENANCE_KM_ID, "TYPE_MAINTENANCE_MILEAGE", 0, 100_000),
        MAINTENANCE_DAYS(MAINTENANCE_DAYS_ID, "TYPE_MAINTENANCE_TIME", 0, 2000),

        TIRE_PRESSURE_FL(KEY_TIRE_P_FL, TIRE_PRESSURE_ID, 1, "TIRE_PRESSURE_FL", 0.5, 6.0, false),
        TIRE_PRESSURE_FR(KEY_TIRE_P_FR, TIRE_PRESSURE_ID, 2, "TIRE_PRESSURE_FR", 0.5, 6.0, false),
        TIRE_PRESSURE_RL(KEY_TIRE_P_RL, TIRE_PRESSURE_ID, 4, "TIRE_PRESSURE_RL", 0.5, 6.0, false),
        TIRE_PRESSURE_RR(KEY_TIRE_P_RR, TIRE_PRESSURE_ID, 8, "TIRE_PRESSURE_RR", 0.5, 6.0, false),
        TIRE_TEMP_FL(KEY_TIRE_T_FL, TIRE_TEMP_ID, 1, "TIRE_TEMPERATURE_FL", -40, 150, false),
        TIRE_TEMP_FR(KEY_TIRE_T_FR, TIRE_TEMP_ID, 2, "TIRE_TEMPERATURE_FR", -40, 150, false),
        TIRE_TEMP_RL(KEY_TIRE_T_RL, TIRE_TEMP_ID, 4, "TIRE_TEMPERATURE_RL", -40, 150, false),
        TIRE_TEMP_RR(KEY_TIRE_T_RR, TIRE_TEMP_ID, 8, "TIRE_TEMPERATURE_RR", -40, 150, false);

        final int key;
        final int id;
        final int area;
        final String name;
        final double min, max;
        final boolean intType;

        Signal(int id, String name, double min, double max) {
            this(id, id, 0, name, min, max, false);
        }

        Signal(int id, String name, double min, double max, boolean intType) {
            this(id, id, 0, name, min, max, intType);
        }

        Signal(int key, int id, int area, String name, double min, double max, boolean intType) {
            this.key = key;
            this.id = id;
            this.area = area;
            this.name = name;
            this.min = min;
            this.max = max;
            this.intType = intType;
        }

        boolean integerType() { return intType; }

        boolean valid(double value) {
            if (!Double.isFinite(value)) return false;
            if (this == GEAR) return value == 1 || value == 2 || value == 4 || value == 8;
            if (intType) return value == Math.rint(value) && value >= min && value <= max;
            return value >= min && value <= max;
        }
    }

    private static final Map<Integer, Signal> BY_KEY = new HashMap<>();
    private static final Map<Long, Signal> BY_ID_AREA = new HashMap<>();
    static {
        for (Signal s : Signal.values()) {
            BY_KEY.put(s.key, s);
            BY_ID_AREA.put(idAreaKey(s.id, s.area), s);
        }
    }

    private static long idAreaKey(int id, int area) {
        return (((long) id) << 32) | (area & 0xFFFF_FFFFL);
    }

    static Signal byKey(int key) { return BY_KEY.get(key); }

    static Signal byIdAndArea(int id, int area) { return BY_ID_AREA.get(idAreaKey(id, area)); }

    /** Signals present only on PHEV DX11 (Lynk & Co 08), omitted on pure-EV SiEngine cars like Z20. */
    static boolean isHybridOnly(Signal s) {
        switch (s) {
            case CLUSTER:
            case CHARGE_TARGET:
            case FUEL_RANGE:
            case COMBINED_RANGE:
            case FUEL_PERCENT:
            case HYBRID_HOLD_SOC:
            case HYBRID_BATTERY_MODE:
            case ENGINE_MILEAGE:
            case FUEL_SAVED:
            case TRIP_AVG_FUEL:
                return true;
            default:
                return false;
        }
    }

    /** Signals added specifically for E335 (Lynk & Co Z20); kept off 2023 DX11 subscriptions. */
    static boolean isZ20Only(Signal s) {
        return s == Signal.Z20_CLUSTER || s == Signal.CHARGING_RANGE;
    }

    /** VHAL tire temperature carries a -100 °C offset on Z20/P171 and FL glitch on DS11; APVP TireMsgT replace it there. */
    static boolean isVhalTireTemp(Signal s) {
        return s == Signal.TIRE_TEMP_FL || s == Signal.TIRE_TEMP_FR
                || s == Signal.TIRE_TEMP_RL || s == Signal.TIRE_TEMP_RR;
    }

    /** VHAL tire pressure reports kPa (e.g. 254.0) on P171 and bar (e.g. 2.40) on DX11/DS11/Z20. */
    static boolean isVhalTirePressure(Signal s) {
        return s == Signal.TIRE_PRESSURE_FL || s == Signal.TIRE_PRESSURE_FR
                || s == Signal.TIRE_PRESSURE_RL || s == Signal.TIRE_PRESSURE_RR;
    }

    /** Normalizes kPa tire pressure (50..600 kPa -> 0.50..6.00 bar) while leaving bar readings untouched. */
    static double normalizeValue(Signal s, double value) {
        if (isVhalTirePressure(s) && value >= 50.0 && value <= 600.0) {
            return Math.round(value) / 100.0;
        }
        return value;
    }

    static boolean isDcChargingState(double v) { return v == 15 || v == 24 || v == 28; }
    static boolean isAcChargingState(double v) { return v == 2 || v == 30; }
    static boolean isIdleChargeState(double v) {
        return v == 0 || v == 1 || v == 3 || v == 4 || v == 6 || v == 7 || v == 9 || v == 10 || v == 25 || v == 26;
    }
    static boolean isConnectedPlugState(double v) {
        return v == 2 || v == 9 || v == 13 || v == 14 || v == 19 || v == 20 || v == 21;
    }
    static boolean isDisconnectedPlugState(double v) { return v == 0 || v == 10 || v == 18; }

    static String chargeStateLabel(double v) {
        if (isDcChargingState(v)) return "DC CHARGE";
        if (isAcChargingState(v)) return "AC CHARGE";
        if (v == 8) return "V2L";
        if (v == 5) return "Heating";
        if (isIdleChargeState(v)) return "Idle";
        return UiFormat.fixed(v, 0, "");
    }

    static String connectorStateLabel(double v) {
        if (isConnectedPlugState(v)) return "Connected";
        if (isDisconnectedPlugState(v)) return "Disconnected";
        return UiFormat.fixed(v, 0, "");
    }

    /** VHAL HYBRID_FUNC_BATTERY_MODE (0x214075e3): 1=Regular, 2=Battery hold, 3=Force charge. */
    static String hybridBatteryModeLabel(double v) {
        switch ((int) Math.rint(v)) {
            case 1: return "Regular";
            case 2: return "Battery hold";
            case 3: return "Force charge";
            default: return UiFormat.fixed(v, 0, "");
        }
    }

    /** APVP PrpsnHvBattUsgModAct: 1=Regular, 2=Battery hold, 3=Smart hold, 4=Force charge. */
    static String apvpBatteryUsageLabel(double v) {
        switch ((int) Math.rint(v)) {
            case 0: return "None";
            case 1: return "Regular";
            case 2: return "Battery hold";
            case 3: return "Smart hold";
            case 4: return "Force charge";
            default: return UiFormat.fixed(v, 0, "");
        }
    }

    /** VHAL SETTING_FUNC_ENERGY_REGENERATION (0x21407008). */
    static String regenLevelLabel(double v) {
        switch ((int) Math.rint(v)) {
            case 0: return "Off";
            case 1: return "Low";
            case 2: return "Medium";
            case 3: return "High";
            case 4: return "Auto";
            default: return UiFormat.fixed(v, 0, "");
        }
    }

    /** VHAL DRIVE_MODE_SELECT (0x2140710c), verified against DX11 AdaptAPI DriveMode$1 packed-switch. */
    static String driveModeLabel(double v) {
        switch ((int) Math.rint(v)) {
            case 0: return "Eco";
            case 1: return "Comfort";
            case 2: return "Sport";
            case 5: return "Pure EV";
            case 6: return "Super Range";
            case 7: return "Performance";
            case 8: return "Snow";
            case 11: return "PHEV";
            case 13: return "AWD";
            case 14: return "Battery save";
            case 15: return "Hybrid Eco";
            case 16: return "Standard";
            case 17: return "eAWD";
            case 18: return "Off-road";
            case 21: return "Adaptive";
            case 23: return "Custom";
            default: return UiFormat.fixed(v, 0, "");
        }
    }

    /** VHAL CHARGE_FUNC_BATTERY_WARNING_COLOR (0x214075e0): 1=Normal, 2=Yellow warning. */
    static String batteryWarningLabel(double v) {
        switch ((int) Math.rint(v)) {
            case 1: return "Normal";
            case 2: return "Yellow warning";
            default: return UiFormat.fixed(v, 0, "");
        }
    }

    /** VHAL BATTERY_THERMAL_RUNAWAY (0x2140758b): 0=Normal. */
    static String thermalRunawayLabel(double v) {
        return Math.rint(v) == 0 ? "Normal" : "Alert";
    }

    /** VHAL CHARGE_FUNC_CHARGING_PLUG_TYPE (0x214072ae). */
    static String plugTypeLabel(double v) {
        switch ((int) Math.rint(v)) {
            case 0: return "Unplugged";
            case 1: return "AC";
            case 2: return "DC";
            case 3: return "V2L";
            case 4: return "Not matched";
            case 5: return "Waiting";
            default: return UiFormat.fixed(v, 0, "");
        }
    }

    /** APVP HvBattSupChrgThermSts (ThermSts1). */
    static String thermPrecondLabel(double v) {
        switch ((int) Math.rint(v)) {
            case 0: return "Idle";
            case 1: return "Prestart";
            case 2: return "Standby";
            case 3: return "Active";
            case 4: return "Off";
            default: return UiFormat.fixed(v, 0, "");
        }
    }

    /** APVP DispOfPrpsnMod (DispOfPrpsnMod4). */
    static String propulsionStateLabel(double v) {
        switch ((int) Math.rint(v)) {
            case 0: return "Not ready";
            case 1: return "AC charging";
            case 2: return "EV + Engine";
            case 3: return "EV + Engine + Charge";
            case 4: return "Engine drive";
            case 5: return "Engine + Charge";
            case 6: return "Pure EV";
            case 7: return "Standstill";
            case 8: return "Engine idle";
            case 9: return "Engine charging";
            case 14: return "EV + Engine charge";
            case 15: return "Hybrid drive";
            default: return UiFormat.fixed(v, 0, "");
        }
    }

    private final Map<Signal, Double> stream = new EnumMap<>(Signal.class);
    private final Map<Signal, Double> manager = new EnumMap<>(Signal.class);
    private long updatedAt;

    synchronized void update(int id, int area, double value, boolean floating) {
        Signal s = byIdAndArea(id, area);
        if (s == null) return;
        double normalized = normalizeValue(s, value);
        if (floating != s.integerType() && s.valid(normalized)) {
            stream.put(s, normalized);
            updatedAt = System.currentTimeMillis();
        } else {
            invalidate(id, area);
        }
    }

    synchronized void invalidate(int id, int area) {
        Signal s = byIdAndArea(id, area);
        if (s != null) {
            stream.remove(s);
            manager.remove(s);
        }
    }

    synchronized void disconnect() { stream.clear(); }

    /** Refresh the public CarPropertyManager fallback off the UI thread, also dropping failed previous reads. */
    void poll(Context context) {
        Object car = CarProps.manager(context);
        Map<Signal, Double> current = new EnumMap<>(Signal.class);
        for (Signal s : Signal.values()) {
            if (!VehicleProfile.hasCombustionEngine() && isHybridOnly(s)) continue;
            if (VehicleProfile.usesApvpTireTemps() && isVhalTireTemp(s)) continue;
            if (VehicleProfile.usesApvpChargeTargetFeedback() && s == Signal.CHARGE_TARGET) continue;
            if (s == Signal.Z20_CLUSTER && !VehicleProfile.usesNewSiEngineClusterSoc()) continue;
            if (s == Signal.CHARGING_RANGE && VehicleProfile.hasCombustionEngine()) continue;
            synchronized (this) { if (stream.containsKey(s)) continue; }
            Number result = CarProps.readArea(car, s.id, s.area, s.integerType() ? Integer.class : Float.class);
            if (result != null) {
                double normalized = normalizeValue(s, result.doubleValue());
                if (s.valid(normalized)) current.put(s, normalized);
            }
        }
        synchronized (this) {
            manager.clear();
            manager.putAll(current);
            if (!current.isEmpty()) updatedAt = System.currentTimeMillis();
        }
    }

    synchronized CarSignals.Value reading(Signal signal) {
        if (signal == null) return CarSignals.Value.NONE;
        Double v = stream.get(signal);
        if (v != null) return new CarSignals.Value(v, "VHAL " + signal.name);
        v = manager.get(signal);
        return v == null ? CarSignals.Value.NONE : new CarSignals.Value(v, "CarPropertyManager " + signal.name);
    }

    synchronized boolean available() { return !stream.isEmpty() || !manager.isEmpty(); }
    synchronized long updatedAt() { return updatedAt; }
}
