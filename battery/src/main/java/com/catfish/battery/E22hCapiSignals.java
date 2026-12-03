package com.catfish.battery;

import com.catfish.battery.EvccApiProtocol.PropertySelector;
import com.catfish.battery.EvccApiProtocol.Source;
import com.catfish.battery.EvccApiProtocol.Status;
import com.catfish.battery.EvccApiProtocol.Value;
import com.catfish.battery.EvccApiProtocol.ValueType;

import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure read-only signal definitions and decoders for the Geely Geome Xingyuan (E22H / IHU801G, Android 9 ECARX E02)
 * delivered over EVCC Open API's CAPI source.
 *
 * Every property ID, byte layout, offset and scale factor was audited on a real E22H head unit against CarService
 * (VehiclePropModule) and the OEM AutoEnergy app (CarEnergyManager) on 2026-12-03.
 */
final class E22hCapiSignals {
    // Dedicated internal keys for E22H-specific signals (outside APVP / VHAL / CAN / CapiHybrid namespaces)
    static final int AC_CHARGE_KW = 0x7F030001;
    static final int VEH_CHARGE_STS = 0x7F030002;
    static final int PACK_WORK_STS = 0x7F030003;
    static final int OBC_CC_LINE = 0x7F030004;
    static final int OBC_CP_LINE = 0x7F030005;
    static final int DC_CC2_LINE = 0x7F030006;
    static final int V2L_CC_LINE = 0x7F030007;
    static final int ENERGY_DISP_RAW = 0x7F030008;
    static final int TRIP_AVG_ELC = 0x7F030009;
    static final int DRIVE_POWER_W = 0x7F03000A;
    static final int OTHER_POWER_W = 0x7F03000B;

    // Verified CAPI property IDs (area 0, read-only)
    static final int PROP_SOC = 0x287002A3;            // INFO_ID_BMSH_BATTSOC (Float %)
    static final int PROP_SOC_RAW = 0x287001AF;        // INFO_ID_BATTERY_REMAINING_CAPACITY (u16le / 10 %)
    static final int PROP_BATT_VOLT = 0x287003A7;      // INFO_ID_BMSH_BATTVOLT (Float V)
    static final int PROP_HV_BUS_VOLT = 0x287002A0;    // INFO_ID_BMSH_HVBUSVOLT (u16le V)
    static final int PROP_BATT_CURR = 0x287002A1;      // INFO_ID_BMSH_BATTCURR (u16le / 10 - 500 A; <0 charge)
    static final int PROP_BATT_CURR_ALT = 0x287001B0;  // INFO_ID_BATTERY_CURR (u16le / 10 - 500 A)
    static final int PROP_BATT_TEMP_AVG = 0x287003A6;  // INFO_ID_BMSH_BATTTEMPAVG (Float C; CarService raw - 40)
    static final int PROP_RANGE = 0x11600308;          // RANGE_REMAINING (Float km)
    static final int PROP_RANGE_ALT = 0x287001AD;      // INFO_ID_PURE_ELECTRIC_MILEAGE (Float km)
    static final int PROP_RANGE_MODE = 0x28700337;     // INFO_ID_MMI_ODOMETERREQ (false/0 rated, true/1 dynamic)
    static final int PROP_ODOMETER = 0x11600204;       // PERF_ODOMETER (Float 0.1 km)
    static final int PROP_ODOMETER_ALT = 0x287000A3;   // INFO_ID_IPKINFO_TOTAL_ODO (Float 0.1 km)
    static final int PROP_SPEED = 0x11600207;          // PERF_VEHICLE_SPEED (Float km/h; sentinel 0xB3FA = 460.74 km/h)
    static final int PROP_SPEED_ALT = 0x28700240;      // INFO_ID_IPKFUEL_VEHICLE_SPEED (Float km/h)
    static final int PROP_GEAR = 0x11400401;           // CURRENT_GEAR (Int 4=P, 2=R, 1=N, 8=D)
    static final int PROP_GEAR_ALT = 0x287000EC;       // INFO_ID_VDRIVEINFO_GEAR_POSITION (Int)
    static final int PROP_LV_VOLT = 0x287000E4;        // INFO_ID_VPOWERINFO_BATTERY_VOL (u16le / 10 V)
    static final int PROP_DCDC_ACTIVE = 0x28700365;    // INFO_ID_IPU_DCDCACTVD (u8 0/1)
    static final int PROP_DC_CHARGE_KW = 0x287002A2;   // INFO_ID_BMSH_DCCHGPWR (u16le / 2 kW)
    static final int PROP_OBC_VOLT = 0x287002C7;       // INFO_ID_OBC_UINACT (u16le / 10 V)
    static final int PROP_OBC_CURR = 0x2870029D;       // INFO_ID_OBC_IINACT (u16le / 10 A)
    static final int PROP_AC_ETA = 0x287001AE;         // INFO_ID_AC_CHARGING_REMAINING_TIME (u16le min)
    static final int PROP_AC_ETA_ALT = 0x2870029E;     // INFO_ID_BMSH_ACCHGTIMEREMAIN (u16le min)
    static final int PROP_AC_CHARGE_KW = 0x2870035B;   // INFO_ID_CHRGDISCHRGPWRACT (u8 / 10 kW)
    static final int PROP_VEH_CHARGE_STS = 0x28700114; // INFO_ID_VEH_CHARGE_STS (u8)
    static final int PROP_PACK_WORK_STS = 0x287001AC;  // INFO_ID_HIGH_VOLTAGE_BATTERY_PACK_WORK_STATUS (u8)
    static final int PROP_OBC_CC = 0x287002A5;         // INFO_ID_OBC_ONBDCCLINE (u8; 1 = AC plug)
    static final int PROP_OBC_CP = 0x287002A7;         // INFO_ID_OBC_ONBDCPLINE (u8; 0/2/3 = AC pilot)
    static final int PROP_DC_CC2 = 0x2870022F;         // INFO_ID_CC2_LINK_STATE (u8; 1/2 = DC plug)
    static final int PROP_V2L_CC = 0x287002AF;         // INFO_ID_ONBDDISCHRGRCCLINE_EV (u8; 2 = V2L plug)
    static final int PROP_TRIP_AVG_ELC = 0x287002AD;   // INFO_ID_VCU_PWRCNSAVG1 (Float kWh/100km)
    static final int PROP_ENERGY_DISP = 0x2870035C;    // INFO_ID_ENERGY_CONSUMPTION_DISPLAY (7 bytes)

    enum Encoding {
        SCALAR,
        RANGE_MODE_BOOL,
        U8,
        U8_DIV10,
        U16_LE,
        U16_LE_DIV2,
        U16_LE_DIV10,
        U16_LE_DIV10_MINUS_500,
        ENERGY_DISPLAY_7B
    }

    /** Global VehicleArea (0) for CarService-converted scalar and standard Android VHAL properties. */
    static final int AREA_GLOBAL = 0;
    /** ECARX Android 9 E02 byte[] vendor property zone (134217728) where CarService emits live push events. */
    static final int AREA_ECARX_BYTES = 0x08000000;

    static final class Spec {
        final int propId;
        final int areaId;
        final int key;
        final String label;
        final Encoding encoding;
        final double min, max;
        final PropertySelector selector;
        /** Optional areaId=0 fallback selector for quiet state byte[] properties before their first zone push. */
        final PropertySelector fallbackSelector;

        Spec(int propId, int key, String label, Encoding encoding, double min, double max) {
            this(propId, key, label, encoding, min, max, false);
        }

        Spec(int propId, int key, String label, Encoding encoding, double min, double max, boolean allowAreaZeroFallback) {
            this.propId = propId;
            this.areaId = (encoding == Encoding.SCALAR || encoding == Encoding.RANGE_MODE_BOOL)
                    ? AREA_GLOBAL : AREA_ECARX_BYTES;
            this.key = key;
            this.label = label;
            this.encoding = encoding;
            this.min = min;
            this.max = max;
            this.selector = capi(propId, areaId);
            this.fallbackSelector = (allowAreaZeroFallback && areaId != AREA_GLOBAL)
                    ? capi(propId, AREA_GLOBAL) : null;
        }
    }

    /** Decoded 7-byte payload of INFO_ID_ENERGY_CONSUMPTION_DISPLAY (0x2870035c). */
    static final class EnergyDisplay {
        final double driveW;
        final double climateW;
        final double otherW;

        EnergyDisplay(double driveW, double climateW, double otherW) {
            this.driveW = driveW;
            this.climateW = climateW;
            this.otherW = otherW;
        }
    }

    static final List<Spec> SPECS = buildSpecs();
    private static final Map<Integer, Spec> BY_PROP_ID = indexByProp();

    private E22hCapiSignals() { }

    static PropertySelector capi(int propId, int areaId) {
        return new PropertySelector(propId & 0xFFFF_FFFFL, "", Source.CAPI, areaId, null);
    }

    private static List<Spec> buildSpecs() {
        List<Spec> s = new java.util.ArrayList<>();
        // Charge level
        s.add(new Spec(PROP_SOC, CarSignals.TYPE_EV_BATTERY_PERCENTAGE, "INFO_ID_BMSH_BATTSOC", Encoding.SCALAR, 0, 100));
        s.add(new Spec(PROP_SOC_RAW, CarSignals.TYPE_EV_BATTERY_PERCENTAGE, "INFO_ID_BATTERY_REMAINING_CAPACITY", Encoding.U16_LE_DIV10, 0, 100));
        // Pack electrical & thermal
        s.add(new Spec(PROP_BATT_VOLT, VehicleBatteryReader.BATT_VOLTAGE_V, "INFO_ID_BMSH_BATTVOLT", Encoding.SCALAR, 50, 1000));
        s.add(new Spec(PROP_HV_BUS_VOLT, VehicleBatteryReader.BATT_VOLTAGE_V, "INFO_ID_BMSH_HVBUSVOLT", Encoding.U16_LE, 50, 1000));
        s.add(new Spec(PROP_BATT_CURR, VehicleBatteryReader.BATT_CURRENT_A, "INFO_ID_BMSH_BATTCURR", Encoding.U16_LE_DIV10_MINUS_500, -600, 600));
        s.add(new Spec(PROP_BATT_CURR_ALT, VehicleBatteryReader.BATT_CURRENT_A, "INFO_ID_BATTERY_CURR", Encoding.U16_LE_DIV10_MINUS_500, -600, 600));
        s.add(new Spec(PROP_BATT_TEMP_AVG, VehicleBatteryReader.HV_TEMP_AVG_C, "INFO_ID_BMSH_BATTTEMPAVG", Encoding.SCALAR, -40, 120));
        // Driving & range
        s.add(new Spec(PROP_RANGE, VehicleBatteryReader.RANGE_KM, "RANGE_REMAINING", Encoding.SCALAR, 0, 1500));
        s.add(new Spec(PROP_RANGE_ALT, VehicleBatteryReader.RANGE_KM, "INFO_ID_PURE_ELECTRIC_MILEAGE", Encoding.SCALAR, 0, 1500));
        s.add(new Spec(PROP_RANGE_MODE, ApvpBatteryStream.RANGE_MODE, "INFO_ID_MMI_ODOMETERREQ", Encoding.RANGE_MODE_BOOL, 1, 2));
        s.add(new Spec(PROP_ODOMETER, CarSignals.PERF_ODOMETER, "PERF_ODOMETER", Encoding.SCALAR, 0, 2_000_000));
        s.add(new Spec(PROP_ODOMETER_ALT, CarSignals.PERF_ODOMETER, "INFO_ID_IPKINFO_TOTAL_ODO", Encoding.SCALAR, 0, 2_000_000));
        s.add(new Spec(PROP_SPEED, CarSignals.PERF_VEHICLE_SPEED, "PERF_VEHICLE_SPEED", Encoding.SCALAR, 0, 300));
        s.add(new Spec(PROP_SPEED_ALT, CarSignals.PERF_VEHICLE_SPEED, "INFO_ID_IPKFUEL_VEHICLE_SPEED", Encoding.SCALAR, 0, 300));
        s.add(new Spec(PROP_GEAR, CarSignals.CURRENT_GEAR, "CURRENT_GEAR", Encoding.SCALAR, 1, 8));
        s.add(new Spec(PROP_GEAR_ALT, CarSignals.CURRENT_GEAR, "INFO_ID_VDRIVEINFO_GEAR_POSITION", Encoding.SCALAR, 1, 8));
        // 12 V & DC-DC (state/slow byte[] signals allow area=0 fallback until a live zone 0x08000000 event fires)
        s.add(new Spec(PROP_LV_VOLT, VehicleBatteryReader.LV_BATTERY_V, "INFO_ID_VPOWERINFO_BATTERY_VOL", Encoding.U16_LE_DIV10, 6, 20, true));
        s.add(new Spec(PROP_DCDC_ACTIVE, VehicleBatteryReader.DCDC_ACTIVE, "INFO_ID_IPU_DCDCACTVD", Encoding.U8, 0, 1, true));
        // Charging & OBC
        s.add(new Spec(PROP_DC_CHARGE_KW, VehicleBatteryReader.DC_CHARGE_KW, "INFO_ID_BMSH_DCCHGPWR", Encoding.U16_LE_DIV2, 0, 400, true));
        s.add(new Spec(PROP_OBC_VOLT, 308282952, "INFO_ID_OBC_UINACT", Encoding.U16_LE_DIV10, 0, 1000, true));
        s.add(new Spec(PROP_OBC_CURR, 308282950, "INFO_ID_OBC_IINACT", Encoding.U16_LE_DIV10, 0, 200, true));
        s.add(new Spec(PROP_AC_ETA, 306185647, "INFO_ID_AC_CHARGING_REMAINING_TIME", Encoding.U16_LE, 0, 1440, true));
        s.add(new Spec(PROP_AC_ETA_ALT, 306185647, "INFO_ID_BMSH_ACCHGTIMEREMAIN", Encoding.U16_LE, 0, 1440, true));
        s.add(new Spec(PROP_AC_CHARGE_KW, AC_CHARGE_KW, "INFO_ID_CHRGDISCHRGPWRACT", Encoding.U8_DIV10, 0, 25));
        s.add(new Spec(PROP_VEH_CHARGE_STS, VEH_CHARGE_STS, "INFO_ID_VEH_CHARGE_STS", Encoding.U8, 0, 31, true));
        s.add(new Spec(PROP_PACK_WORK_STS, PACK_WORK_STS, "INFO_ID_HIGH_VOLTAGE_BATTERY_PACK_WORK_STATUS", Encoding.U8, 0, 31, true));
        s.add(new Spec(PROP_OBC_CC, OBC_CC_LINE, "INFO_ID_OBC_ONBDCCLINE", Encoding.U8, 0, 15, true));
        s.add(new Spec(PROP_OBC_CP, OBC_CP_LINE, "INFO_ID_OBC_ONBDCPLINE", Encoding.U8, 0, 15, true));
        s.add(new Spec(PROP_DC_CC2, DC_CC2_LINE, "INFO_ID_CC2_LINK_STATE", Encoding.U8, 0, 15, true));
        s.add(new Spec(PROP_V2L_CC, V2L_CC_LINE, "INFO_ID_ONBDDISCHRGRCCLINE_EV", Encoding.U8, 0, 15, true));
        // Trip average consumption & energy display breakdown
        s.add(new Spec(PROP_TRIP_AVG_ELC, TRIP_AVG_ELC, "INFO_ID_VCU_PWRCNSAVG1", Encoding.SCALAR, -20, 100));
        s.add(new Spec(PROP_ENERGY_DISP, ENERGY_DISP_RAW, "INFO_ID_ENERGY_CONSUMPTION_DISPLAY", Encoding.ENERGY_DISPLAY_7B, 0, 1));
        return Collections.unmodifiableList(s);
    }

    private static Map<Integer, Spec> indexByProp() {
        Map<Integer, Spec> m = new LinkedHashMap<>();
        for (Spec s : SPECS) m.put(s.propId, s);
        return Collections.unmodifiableMap(m);
    }

    static Spec byPropId(long canonicalId) {
        return BY_PROP_ID.get((int) (canonicalId & 0xFFFF_FFFFL));
    }

    /** Human-readable name: prefer EVCC's non-placeholder name, else the audited VehicleProperty constant. */
    static String displayName(Spec spec, String descriptorName) {
        if (descriptorName != null) {
            String t = descriptorName.trim();
            if (!t.isEmpty() && !t.toUpperCase(Locale.ROOT).startsWith("PROP_0X")) return t;
        }
        return spec.label;
    }

    /** Decodes a scalar E22H CAPI value into canonical app units, or NaN if invalid / out of range / sentinel. */
    static double decodeScalar(Spec spec, Value value, String dataType) {
        if (spec == null || value == null || !value.initialized) return Double.NaN;
        if (!Status.OK.equals(value.status) && !Status.AVAILABLE.equals(value.status)) return Double.NaN;
        double out;
        switch (spec.encoding) {
            case SCALAR:
                out = EvccApiProtocol.parseDouble(value);
                break;
            case RANGE_MODE_BOOL: {
                double raw = EvccApiProtocol.parseDouble(value);
                if (!Double.isFinite(raw)) {
                    int u = parseUnsignedLe(value, 1, dataType);
                    if (u < 0) return Double.NaN;
                    raw = u;
                }
                // CarService VehiclePropModule: odotype == 0 -> INFO_ID_PURE_ELECTRIC_MILEAGE (rated),
                // non-zero -> INFO_ID_VCU_EVDTEODOMETERDYN (dynamic).
                out = raw == 0d ? VehicleProfile.RANGE_RATED : VehicleProfile.RANGE_DYNAMIC;
                break;
            }
            case U8: {
                int u = parseUnsignedLe(value, 1, dataType);
                if (u < 0) return Double.NaN;
                out = u;
                break;
            }
            case U8_DIV10: {
                int u = parseUnsignedLe(value, 1, dataType);
                if (u < 0 || u == 0xFF) return Double.NaN;
                out = u / 10.0;
                break;
            }
            case U16_LE: {
                int u = parseUnsignedLe(value, 2, dataType);
                // 0x7FF / 0x3FFF / 0xFFFF are OEM unavailable sentinels (e.g. ETA when not charging)
                if (u < 0 || u >= 0x3FFF || (spec.key == 306185647 && u >= 2046)) return Double.NaN;
                out = u;
                break;
            }
            case U16_LE_DIV2: {
                int u = parseUnsignedLe(value, 2, dataType);
                if (u < 0 || u >= 0x3FFF) return Double.NaN;
                out = u / 2.0;
                break;
            }
            case U16_LE_DIV10: {
                int u = parseUnsignedLe(value, 2, dataType);
                if (u < 0 || u >= 0x3FFF) return Double.NaN;
                out = u / 10.0;
                break;
            }
            case U16_LE_DIV10_MINUS_500: {
                int u = parseUnsignedLe(value, 2, dataType);
                // AutoEnergy CarEnergyManager: 0x3FFF (16383) is the invalid current sentinel; formula raw / 10.0 - 500.0
                if (u < 0 || u >= 0x3FFF) return Double.NaN;
                out = u / 10.0 - 500.0;
                break;
            }
            default:
                return Double.NaN;
        }
        return Double.isFinite(out) && out >= spec.min && out <= spec.max ? out : Double.NaN;
    }

    /**
     * Decodes INFO_ID_ENERGY_CONSUMPTION_DISPLAY (0x2870035c, 7 bytes) per AutoEnergy.processEnergyConsumptionData:
     * bytes[0..1] u16le -> (raw / 10.0 - 204.0) kW drive power;
     * byte[2] u8 -> 0.1 kW cabin AC power;
     * byte[3] u8 -> 0.1 kW other aux power.
     */
    static EnergyDisplay decodeEnergyDisplay(Value value, String dataType) {
        int[] b = parseBytes(value, 7, dataType);
        if (b == null || b.length < 4) return null;
        int rawDrive = b[0] | (b[1] << 8);
        double driveW = rawDrive < 0x3FFF ? (rawDrive / 10.0 - 204.0) * 1000.0 : Double.NaN;
        if (Double.isFinite(driveW) && (driveW < -200_000 || driveW > 250_000)) driveW = Double.NaN;
        double climateW = b[2] < 0xFF ? b[2] * 100.0 : Double.NaN;
        double otherW = b[3] < 0xFF ? b[3] * 100.0 : Double.NaN;
        if (!Double.isFinite(driveW) && !Double.isFinite(climateW) && !Double.isFinite(otherW)) return null;
        return new EnergyDisplay(driveW, climateW, otherW);
    }

    /**
     * Synthesizes canonical AC plug handle (1 = connected, 0 = disconnected) from E22H OBC CC/CP and DC CC2 lines,
     * matching AutoEnergy.processChargingPlugState. Returns null when plug lines have not been observed yet.
     */
    static Double acHandle(Double ccLine, Double cpLine, Double dcCc2) {
        if (ccLine == null && cpLine == null) return null;
        int cc = ccLine == null ? 0 : (int) Math.round(ccLine);
        int cp = cpLine == null ? 0 : (int) Math.round(cpLine);
        int dc = dcCc2 == null ? 0 : (int) Math.round(dcCc2);
        boolean acConnected = cc == 1 && (cp == 0 || cp == 2 || cp == 3) && dc == 0;
        return acConnected ? 1.0 : 0.0;
    }

    /**
     * Synthesizes canonical DC fast-charge plug handle (1 = connected, 0 = disconnected) from E22H CC/CP/CC2 lines,
     * matching AutoEnergy.processChargingPlugState.
     */
    static Double dcHandle(Double ccLine, Double cpLine, Double dcCc2) {
        if (dcCc2 == null) return null;
        int cc = ccLine == null ? 0 : (int) Math.round(ccLine);
        int cp = cpLine == null ? 0 : (int) Math.round(cpLine);
        int dc = (int) Math.round(dcCc2);
        boolean dcConnected = cc == 0 && cp == 0 && (dc == 1 || dc == 2);
        return dcConnected ? 1.0 : 0.0;
    }

    /** Whether E22H reports an active V2L discharge gun on INFO_ID_ONBDDISCHRGRCCLINE_EV (2 = connected). */
    static boolean v2lPlugged(Double v2lCc) {
        return v2lCc != null && Math.round(v2lCc) == 2L;
    }

    /**
     * Parses a little-endian unsigned integer (1..4 bytes) from an EVCC CAPI byte[] Value.
     * Supports BYTES_BASE64, "base64:...", JSON/bracketed byte arrays ("[38, 19]" or "[-98, 19]"),
     * comma-separated decimals ("38, 19"), space/colon-separated hex bytes ("26 13", "0x26 0x13", "26:13"),
     * continuous hex strings of exact expected width when typed as Bytes, and pre-converted scalar integers.
     */
    static int parseUnsignedLe(Value v, int expectedBytes, String dataType) {
        if (v == null || !v.initialized) return -1;
        if (!Status.OK.equals(v.status) && !Status.AVAILABLE.equals(v.status)) return -1;
        if (ValueType.LONG.equals(v.type) && v.longValue != null) {
            long lv = v.longValue;
            return lv >= 0 && lv <= 0xFFFF_FFFFL ? (int) lv : -1;
        }
        if (ValueType.DOUBLE.equals(v.type) && v.doubleValue != null && Double.isFinite(v.doubleValue)) {
            double d = v.doubleValue;
            return d >= 0 && d <= 0xFFFF_FFFFL && d == Math.rint(d) ? (int) d : -1;
        }
        if (ValueType.BOOLEAN.equals(v.type) && v.booleanValue != null) {
            return v.booleanValue ? 1 : 0;
        }
        int[] bytes = parseBytes(v, expectedBytes, dataType);
        if (bytes != null && bytes.length > 0 && bytes.length <= 4) {
            int acc = 0;
            int n = Math.min(bytes.length, expectedBytes);
            for (int i = 0; i < n; i++) acc |= (bytes[i] & 0xFF) << (i * 8);
            return acc;
        }
        // Single plain integer string fallback (e.g. "34" or "4902" or "34 (0x22)")
        String text = preferredText(v);
        if (text != null) {
            String t = text.trim();
            if (t.matches("[0-9]+(?:\\s*\\(0[xX][0-9a-fA-F]+\\))?")) {
                double d = EvccApiProtocol.parseDouble(v);
                if (Double.isFinite(d) && d >= 0 && d <= 0xFFFF_FFFFL && d == Math.rint(d)) return (int) d;
            }
        }
        return -1;
    }

    /** Extracts unsigned 0..255 bytes from an EVCC CAPI Value, or null if not a byte-sequence representation. */
    static int[] parseBytes(Value v, int expectedBytes, String dataType) {
        if (v == null || !v.initialized) return null;
        if (!Status.OK.equals(v.status) && !Status.AVAILABLE.equals(v.status)) return null;
        if (ValueType.BYTES_BASE64.equals(v.type)) {
            return decodeBase64(preferredText(v));
        }
        String text = preferredText(v);
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty()) return null;
        if (t.regionMatches(true, 0, "base64:", 0, 7)) {
            return decodeBase64(t.substring(7).trim());
        }
        // Bracketed array: "[33]", "[38, 19]", "[-98, 19]", "[0x26, 0x13]", "[26 13]"
        // Single-element bracketed tokens like "[33]" are decimal JSON byte arrays, never implicit hex.
        if (t.startsWith("[") && t.endsWith("]")) {
            String inner = t.substring(1, t.length() - 1).trim();
            if (inner.isEmpty()) return null;
            boolean spaceHex = !inner.contains(",") && inner.matches(".*\\s+.*");
            return inner.contains(",") ? parseDelimitedBytes(inner, ",", false)
                    : parseDelimitedBytes(inner, "\\s+", spaceHex);
        }
        // Comma-separated bytes without brackets: "38, 19" or "-98, 19"
        if (t.contains(",")) {
            return parseDelimitedBytes(t, ",", false);
        }
        // Colon-separated hex bytes: "26:13" or "f8:07:00:01:65:03:00"
        if (t.contains(":")) {
            return parseDelimitedBytes(t, ":", true);
        }
        // Space-separated hex bytes: "26 13", "0x26 0x13", "f8 07 00 01 65 03 00"
        if (t.matches("(?i)(?:0x)?[0-9a-f]{1,2}(?:\\s+(?:0x)?[0-9a-f]{1,2})+")) {
            return parseDelimitedBytes(t, "\\s+", true);
        }
        // Single "0x..." hex byte(s): "0x22" or "0x2613" or "0xf8070001650300"
        if (t.startsWith("0x") || t.startsWith("0X")) {
            String hex = t.substring(2);
            if (!hex.isEmpty() && hex.matches("[0-9a-fA-F]+")) {
                if (hex.length() == 1) hex = "0" + hex;
                if (hex.length() % 2 == 0) return parseContinuousHex(hex);
            }
            return null;
        }
        // Continuous hex string without prefix: accepted when expectedBytes * 2 matches AND either
        // contains hex letters a-f, starts with 0 on multi-byte, expectedBytes >= 3, or descriptor says Bytes.
        boolean bytesHint = dataType != null && dataType.toLowerCase(Locale.ROOT).contains("byte");
        if (expectedBytes > 0 && t.length() == expectedBytes * 2 && t.matches("[0-9a-fA-F]+")) {
            boolean hasHexAlpha = t.matches(".*[a-fA-F].*");
            boolean leadingZero = t.startsWith("0");
            if (hasHexAlpha || leadingZero || expectedBytes >= 3 || bytesHint) {
                return parseContinuousHex(t);
            }
        }
        return null;
    }

    private static String preferredText(Value v) {
        if (v.stringValue != null && !v.stringValue.trim().isEmpty()) return v.stringValue;
        if (v.rawValue != null && !v.rawValue.trim().isEmpty()) return v.rawValue;
        if (v.displayValue != null && !v.displayValue.trim().isEmpty()) return v.displayValue;
        return null;
    }

    private static int[] decodeBase64(String b64) {
        if (b64 == null || b64.isEmpty()) return null;
        try {
            byte[] raw = Base64.getDecoder().decode(b64);
            int[] out = new int[raw.length];
            for (int i = 0; i < raw.length; i++) out[i] = raw[i] & 0xFF;
            return out;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int[] parseDelimitedBytes(String body, String regex, boolean defaultHex) {
        String[] parts = body.trim().split(regex);
        if (parts.length == 0) return null;
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String tok = parts[i].trim();
            if (tok.isEmpty()) return null;
            int val;
            try {
                if (tok.startsWith("0x") || tok.startsWith("0X")) {
                    val = Integer.parseInt(tok.substring(2), 16);
                } else if (defaultHex || tok.matches("[0-9a-fA-F]{2}") && tok.matches(".*[a-fA-F].*")) {
                    val = Integer.parseInt(tok, 16);
                } else {
                    val = Integer.parseInt(tok, 10);
                }
            } catch (NumberFormatException e) {
                return null;
            }
            if (val < -128 || val > 255) return null;
            out[i] = val & 0xFF;
        }
        return out;
    }

    private static int[] parseContinuousHex(String hex) {
        int n = hex.length() / 2;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            try {
                out[i] = Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16) & 0xFF;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }
}
