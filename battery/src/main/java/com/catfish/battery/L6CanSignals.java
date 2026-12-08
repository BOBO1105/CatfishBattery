package com.catfish.battery;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import com.catfish.battery.NativeCanSignals.Entry;

/** Audited FS12-A1 native definitions. These are separate from the E245 decoder.
 * On the approved IHU040G product / IHU039G device firmware each retained definition agrees across AC, E2, E4, E7, 91 and B0
 * wherever present (including AcEgyDistbn / ThmEgyDistbn in bus1 0x171 and ElecMot2UDc / ElecMot2IDc in bus1 0x482 / 0x489).
 * See docs/findings/2026-12-02-l6-native-can.md. This is not a model-to-pack-capacity lookup.
 */
final class L6CanSignals {
    static final String BUILD_ID = "UNU03000O01061026143152";
    static boolean supportsFirmware(String product, String buildId) {
        // Android Build.PRODUCT is ro.product.name (IHU040G), not ro.build.product / DEVICE (IHU039G).
        return "IHU040G".equals(product) && BUILD_ID.equals(buildId);
    }

    static final Map<Integer, Entry> ENTRIES = entries();
    private static Map<Integer, Entry> entries() {
        Map<Integer, Entry> out = new LinkedHashMap<>();
        add(out, new Entry(VehicleBatteryReader.SOC_APVP, 2, 0x178, "HvBattSoc", 47, 11, false, 0.05, 0.0, "%", 0, 100));
        add(out, new Entry(CarSignals.TYPE_EV_BATTERY_PERCENTAGE, 2, 0x131, "DispHvBattLvlOfChrg", 39, 10, false, 0.1, 0.0, "%", 0, 100));
        add(out, new Entry(VehicleBatteryReader.BATT_VOLTAGE_V, 2, 0x141, "HvBattUDc", 18, 11, false, 0.25, 0.0, "Volt", 1, 1000));
        add(out, new Entry(VehicleBatteryReader.BATT_CURRENT_A, 2, 0x143, "HvBattIDc1", 6, 15, false, 0.1, -1638.0, "A", -1000, 1000));
        add(out, new Entry(VehicleBatteryReader.HV_BATT_CAP, 2, 0x499, "HvBattCap", 7, 16, false, 0.1, 0.0, "Ah", 1, 1000));
        add(out, new Entry(ApvpBatteryStream.CELL_U_MAX, 2, 0x145, "CellUMax", 7, 13, false, 0.001, 0.0, "Volt", 2, 5));
        add(out, new Entry(ApvpBatteryStream.CELL_U_MIN, 2, 0x145, "CellUMin", 47, 13, false, 0.001, 0.0, "Volt", 2, 5));
        add(out, new Entry(VehicleBatteryReader.HV_TEMP_AVG_C, 2, 0x315, "HvBattTAvg", 6, 13, true, 0.1, 0.0, "degC", -40, 120));
        add(out, new Entry(VehicleBatteryReader.HV_TEMP_MIN_C, 2, 0x315, "HvBattTMin", 28, 13, true, 0.1, 0.0, "degC", -40, 120));
        add(out, new Entry(VehicleBatteryReader.HV_TEMP_MAX_C, 2, 0x315, "HvBattTMax", 9, 13, true, 0.1, 0.0, "degC", -40, 120));
        add(out, new Entry(ApvpBatteryStream.SENSOR_COUNT, 2, 0x345, "HvBattCellTNr", 7, 16, false, 1.0, 0.0, "Unitless", 1, 64));
        add(out, new Entry(VehicleBatteryReader.LV_BATTERY_V, 4, 0x16A, "VehBattUSysU", 39, 8, false, 0.1, 0.0, "Volt", 6, 20));
        add(out, new Entry(VehicleBatteryReader.SOC_RAW, 1, 0x138, "BattSocRaw", 409, 10, false, 0.1, 0.0, "%", 0, 100));
        add(out, new Entry(VehicleBatteryReader.DCDC_ACTIVE, 2, 0x14B, "DcDcActvd", 25, 1, false, 1.0, 0.0, "", 0, 1));
        add(out, new Entry(VehicleBatteryReader.DCDC_HI_A, 2, 0x14B, "IDcDcActHiSide", 23, 13, false, 0.1, -410.0, "A", 0, 50));
        add(out, new Entry(VehicleBatteryReader.DCDC_LO_A, 2, 0x149, "IDcDcActLoSideIDcDcActLoSide", 39, 12, false, 0.1, 0.0, "A", 0, 300));
        add(out, new Entry(VehicleBatteryReader.DCDC_W, 1, 0x171, "HvConvPwrAct", 73, 10, false, 20.0, 0.0, "W", 0, 10000));
        add(out, new Entry(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 1, 0x171, "AcEgyDistbn", 7, 10, false, 20.0, 0.0, "W", 0, 20440));
        add(out, new Entry(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W, 1, 0x171, "ThmEgyDistbn", 217, 10, false, 20.0, 0.0, "W", 0, 20440));
        add(out, new Entry(VehicleBatteryReader.ISG_CURRENT_A, 1, 0x35, "IsgIDc", 247, 14, false, 0.1, -818.8, "A", -1000, 1000));
        add(out, new Entry(VehicleBatteryReader.ISG_VOLTAGE_V, 2, 0x156, "IsgUDc", 2, 11, false, 0.25, 0.0, "Volt", 0, 1000));
        // Live FS12-A1 drive + parked engine start (2026-12-03): Isg is P3 traction, ElecMot2 is P1 generator/starter.
        add(out, new Entry(ApvpBatteryStream.WHL_MOT_V, 1, 0x482, "ElecMot2UDc", 447, 11, false, 0.25, 0.0, "Volt", 0, 511.5));
        add(out, new Entry(ApvpBatteryStream.WHL_MOT_A, 1, 0x489, "ElecMot2IDc", 247, 14, false, 0.1, -818.8, "A", -818.8, 818.8));
        add(out, new Entry(VehicleBatteryReader.DC_CHARGE_STATE, 2, 0x288, "DCChrgSt", 39, 4, false, 1.0, 0.0, "", 0, 13));
        add(out, new Entry(VehicleBatteryReader.DC_CHARGE_KW, 2, 0x301, "DCChaPwrAct", 50, 11, false, 0.25, 0.0, "kW", 0, 400));
        add(out, new Entry(306185657, 2, 0x141, "HvSysRlyStsHvSysRlySts", 5, 2, false, 1.0, 0.0, "", 0, 3));
        add(out, new Entry(306185799, 2, 0x216, "OnBdChrgrSt", 22, 4, false, 1.0, 0.0, "", 0, 12));
        add(out, new Entry(308282952, 2, 0x12A, "OnBdChrgrUAct", 50, 11, false, 0.25, 0.0, "Volt", 0, 1000));
        add(out, new Entry(308282950, 2, 0x216, "OnBdChrgrIAct", 2, 12, false, 0.1, -200.0, "A", 0, 1000));
        add(out, new Entry(306185797, 2, 0x218, "OnBdChrgrHndlSts1", 19, 4, false, 1.0, 0.0, "", 0, 10));
        add(out, new Entry(306185645, 2, 0x143, "DCChrgnHndlSts", 23, 3, false, 1.0, 0.0, "", 0, 5));
        add(out, new Entry(306184632, 2, 0x29B, "ChrgLidAcSts", 13, 2, false, 1.0, 0.0, "", 0, 3));
        add(out, new Entry(306184633, 1, 0x235, "ChrgLidDCorAcDcSts", 37, 2, false, 1.0, 0.0, "", 0, 3));
        add(out, new Entry(308282806, 2, 0x296, "TotSingleChrgEgy", 50, 11, false, 0.1, 0.0, "KwH_1", 0, 300));
        add(out, new Entry(306185647, 2, 0x288, "HvBattChrgnTiEstimd", 18, 11, false, 1.0, 0.0, "", 0, 2046));
        add(out, new Entry(308282946, 2, 0x216, "DchaUAct", 52, 11, false, 0.25, 0.0, "Volt", 0, 300));
        add(out, new Entry(308282944, 2, 0x216, "DchaIAct", 47, 11, false, 0.1, 0.0, "A", 0, 100));
        add(out, new Entry(306185807, 2, 0x12A, "DischrgPwrExceedWarn", 28, 1, false, 1.0, 0.0, "", 0, 1));
        add(out, new Entry(306185842, 2, 0x286, "HvBattFullChrgCaution", 6, 1, false, 1.0, 0.0, "", 0, 1));
        add(out, new Entry(306185663, 2, 0x346, "HvBattVoltMaxSerlNr", 23, 8, false, 1.0, 0.0, "Unitless", 1, 200));
        add(out, new Entry(EvccApiChannel.CAN_ENERGY_LEFT, 2, 0x286, "HvBattEgyAvlDcha1", 4, 13, false, 20.0, 0.0, "Wh", 0, 163800));
        add(out, new Entry(EvccApiChannel.CAN_ROOM_WH, 2, 0x298, "HvBattEgyAvlChrg1", 52, 13, false, 20.0, 0.0, "Wh", 0, 163800));
        add(out, new Entry(EvccApiChannel.CAN_SOH_PCT, 2, 0x293, "HvBattEgyCdn", 63, 8, false, 0.5, 0.0, "%", 0.1, 100));
        add(out, new Entry(EvccApiChannel.CAN_SOH_POWER_PCT, 2, 0x301, "HvBattPwrCdn", 7, 8, false, 0.5, 0.0, "%", 0.1, 100));
        add(out, new Entry(EvccApiChannel.CAN_TOT_CHRG_CAP_AH, 2, 0x499, "TotChrgCap", 39, 32, false, 0.01, 0.0, "Ah", 1, 20_000_000));
        add(out, new Entry(EvccApiChannel.CAN_TOT_DCHA_CAP_AH, 2, 0x49C, "TotDchaCap", 7, 32, false, 0.01, 0.0, "Ah", 1, 20_000_000));
        add(out, new Entry(EvccApiChannel.CAN_TOT_CHRG_EGY_WH, 2, 0x341, "TotChrgEgy", 39, 32, false, 1.0, 0.0, "Wh", 1, 1_000_000_000));
        add(out, new Entry(EvccApiChannel.CAN_TOT_DCHA_EGY_WH, 2, 0x478, "TotDchaEgy", 7, 32, false, 1.0, 0.0, "Wh", 1, 1_000_000_000));
        add(out, new Entry(EvccApiChannel.CAN_SOC_MIN, 2, 0x293, "HvBattSocLimMin", 2, 11, false, 0.05, 0.0, "%", 0, 20));
        add(out, new Entry(EvccApiChannel.CAN_SOC_MAX, 2, 0x293, "HvBattSocLimMax", 18, 11, false, 0.05, 0.0, "%", 80, 100));
        add(out, new Entry(EvccApiChannel.CAN_ODOMETER, 1, 0x3F, "BkpOfDstTrvld", 7, 21, false, 1.0, 0.0, "km", 0, 2000000));
        add(out, new Entry(EvccApiChannel.CAN_ODOMETER_HIRES, 1, 0x2D1, "BkpOfDstTrvldHiResl", 15, 25, false, 0.1, 0.0, "km", 0, 2000000));
        add(out, new Entry(ApvpBatteryStream.SPEED_MS, 4, 0x20, "VehSpdLgtA", 38, 15, false, 0.00391, 0.0, "m/s", -100, 100));
        add(out, new Entry(VehicleBatteryReader.EV_RANGE_KM, 1, 0x2D1, "DstEstimdToEmptyForDrvgElecIndcdDstToEmpty", 63, 11, false, 1.0, 0.0, "", 0, 1500));
        add(out, new Entry(ApvpBatteryStream.RANGE_MODE, 1, 0x1B3, "ShowTypOfDTESet", 165, 2, false, 1.0, 0.0, "", 1, 2));
        add(out, new Entry(ApvpBatteryStream.FULL_RANGE, 1, 0x138, "DstEstimdToEmptyForTarSoc1", 495, 10, false, 1.0, 0.0, "", 1, 2000));
        add(out, new Entry(CapiHybridSignals.HOLD_SOC, 1, 0x42, "PrpsnHvBattUsgOfChrgTarSOC", 159, 10, false, 0.1, 0.0, "%", 0, 100));
        add(out, new Entry(ApvpBatteryStream.DX11_ENGINE_RPM, 2, 0x66, "EngNSafeEngN", 30, 15, false, 0.5, 0.0, "rpm", 0, 10000));
        add(out, new Entry(CarSignals.CURRENT_GEAR, 2, 0x4B, "GearLvrIndcn", 27, 3, false, 1.0, 0.0, "", 0, 4));
        add(out, new Entry(CapiHybridSignals.CLIMATE_POWER_W, 1, 0x1C3, "ClimaPwrCns", 10, 11, false, 1.0, 0.0, "W", 0, 2046));
        add(out, new Entry(CapiHybridSignals.BATTERY_CLIMATE_POWER_W, 2, 0x341, "HvBattClimaPwr", 2, 11, false, 100.0, 0.0, "W", 0, 204600));
        return Collections.unmodifiableMap(out);
    }
    private static void add(Map<Integer, Entry> out, Entry entry) { out.put(entry.key, entry); }

    private L6CanSignals() { }
}
