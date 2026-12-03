package com.catfish.battery;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Read-only G733/G636 semantic bindings. Raw cluster encodings are deliberately not physical readings. */
final class BoschBatterySignals {
    static final int CONNECTOR_STATE = 0x7F020001, CHARGE_STATE = 0x7F020002;
    static final class Signal {
        final int key;
        final String source, name;
        final int area;
        final double low, high;
        final boolean whole;

        Signal(int key, String source, String name, double low, double high, boolean whole) {
            this.key = key; this.source = source; this.name = name; this.area = 0;
            this.low = low; this.high = high; this.whole = whole;
        }

        double canonical(double raw) {
            // OEM getters may report Float.MIN_VALUE when no measurement exists. Keep real zero,
            // but never round a subnormal/sentinel into a plausible zero on the dashboard.
            if (!Double.isFinite(raw) || (raw != 0 && Math.abs(raw) < 1e-30)) return Double.NaN;
            if (key == CarSignals.CURRENT_GEAR) return gear(raw);
            if (key == CONNECTOR_STATE) return connector(raw);
            if (key == CHARGE_STATE) return chargeState(raw);
            return Double.isFinite(raw) && raw >= low && raw <= high && (!whole || raw == Math.rint(raw))
                    ? raw : Double.NaN;
        }
    }

    // This is the current displayed energy SOC, distinct from HYBRID_FUNC_BATTERY_SOC (hold target).
    // Neither the CAPI cluster values nor the Sig/Mgr raw values are used without verified conversion/status.
    static final List<Signal> SIGNALS = Collections.unmodifiableList(Arrays.asList(
            new Signal(CarSignals.TYPE_EV_BATTERY_PERCENTAGE, EvccApiProtocol.Source.ADAPT_API,
                    "SETTING_FUNC_HV_BATT_EGY_SOC", 0, 100, true),
            new Signal(CarSignals.CURRENT_GEAR, EvccApiProtocol.Source.ADAPT_API,
                    "SENSOR_TYPE_GEAR", 1, 8, true),
            new Signal(CarSignals.PERF_VEHICLE_SPEED, EvccApiProtocol.Source.ADAPT_API,
                    "SENSOR_TYPE_CAR_SPEED", -100, 100, false),
            new Signal(CONNECTOR_STATE, EvccApiProtocol.Source.ADAPT_API,
                    "CHARGE_FUNC_CHARGING_PLUG_STATE", 0, 4, true),
            new Signal(CHARGE_STATE, EvccApiProtocol.Source.ADAPT_API,
                    "CHARGE_FUNC_HV_BATT_CHRG", 1, 9, true),
            new Signal(CarSignals.PERF_ODOMETER, EvccApiProtocol.Source.ADAPT_API,
                    "SENSOR_TYPE_ODOMETER", 0, 2_000_000, false),
            new Signal(VehicleBatteryReader.EV_RANGE_KM, EvccApiProtocol.Source.ADAPT_API,
                    "SENSOR_TYPE_ENDURANCE_MILEAGE_EV", 0, 1500, false),
            new Signal(VehicleBatteryReader.FUEL_RANGE_KM, EvccApiProtocol.Source.ADAPT_API,
                    "SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL", 0, 2000, false)
    ));

    static Signal match(String source, String name, int area) {
        for (Signal signal : SIGNALS) {
            if (signal.area == area && signal.source.equals(source) && signal.name.equals(name)) return signal;
        }
        return null;
    }

    /** OEM ISensorEvent enum, not CHARGE_FUNC_GEAR_LVL_INDCN (that is an indication level). */
    static double gear(double raw) {
        if (!Double.isFinite(raw) || raw != Math.rint(raw)) return Double.NaN;
        if (raw == 2097712) return 4;
        if (raw == 2097728) return 2;
        if (raw == 2097680) return 1;
        if (raw == 2097696) return 8;
        return Double.NaN;
    }

    /** 0 disconnected, 1 AC connected, 2 DC connected, 3 discharge, 4 waiting. Never charging proof. */
    static double connector(double raw) {
        if (!Double.isFinite(raw) || raw != Math.rint(raw) || raw < 605225489 || raw > 605225493) return Double.NaN;
        return raw - 605225489;
    }

    /** SDK enum 1..9: slow/quick/super/boost/wireless/end/fault/heating/reserving. Default and NONE are unknown. */
    static double chargeState(double raw) {
        if (!Double.isFinite(raw) || raw != Math.rint(raw) || raw < 609223425 || raw > 609223433) return Double.NaN;
        return raw - 609223424;
    }

    /** Connected alone is not charging. Empty string means confirmed idle; null means unknown. */
    static String chargingKind(Double charge, Double connector) {
        if (connector != null && connector == 0) {
            return charge != null && charge >= 1 && charge <= 5 ? null : "";
        }
        if (charge == null) return null;
        if (charge == 6 || charge == 7) return "";
        // The OEM speed/category labels do not prove AC versus DC. Only the connector identifies that.
        if (charge >= 1 && charge <= 5 && connector != null) {
            if (connector == 1) return "ac";
            if (connector == 2) return "dc";
        }
        return null;
    }

    static String connectorLabel(double value) {
        if (value == 0) return "Disconnected";
        if (value == 1) return "AC connected";
        if (value == 2) return "DC connected";
        if (value == 3) return "Discharge connector";
        if (value == 4) return "Connected · waiting";
        return null;
    }

    static String chargeStateLabel(double value) {
        if (!Double.isFinite(value) || value != Math.rint(value)) return null;
        switch ((int) value) {
            case 1: return "Slow charging";
            case 2: return "Quick charging";
            case 3: return "Super charging";
            case 4: return "Boost charging";
            case 5: return "Wireless charging";
            case 6: return "Charging finished";
            case 7: return "Charging fault";
            case 8: return "Battery heating";
            case 9: return "Scheduled charging";
            default: return null;
        }
    }

    private BoschBatterySignals() { }
}
