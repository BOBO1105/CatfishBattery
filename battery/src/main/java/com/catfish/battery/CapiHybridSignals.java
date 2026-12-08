package com.catfish.battery;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Canonical-value guards for the FS12-A1 and bare P145 CAPI / APVP / decoded-CAN routes.
 * Does not decode raw CAN frames, invent missing loads, or apply a static battery specification. */
final class CapiHybridSignals {
    static final int HOLD_SOC = 0x7F040001;
    static final int FUEL_LITERS = 0x7F040002;
    // Separate metrics: neither is proven equivalent to the complete HV cabin/battery thermal split.
    static final int CLIMATE_POWER_W = 0x7F040003, BATTERY_CLIMATE_POWER_W = 0x7F040004;
    static final int CHARGE_TARGET = 291504192, CHARGE_ETA = 306185647, DRIVE_ETA = 308282987;

    private CapiHybridSignals() { }

    /** EVCC's canonical CAN aliases from the FS12-A1 export, not raw frame IDs or decoder bit positions.
     * Bare names are ambiguous across buses. Pin each decoded property and verify its friendly name too;
     * a changed catalog becomes unavailable instead of silently reading a different bus or signal. */
    static final Map<String, String> CAN_REFERENCES = canReferences();
    static final Map<String, String> P145_CAN_REFERENCES = p145CanReferences();

    private static Map<String, String> canReferences() {
        Map<String, String> refs = new LinkedHashMap<>();
        refs.put("AcEgyDistbn", "can:bus1:0x2558f67b/0");
        refs.put("BattSocRaw", "can:bus1:0x53ece930/0");
        refs.put("BkpOfDstTrvld", "can:bus1:0x393c79aa/0");
        refs.put("BkpOfDstTrvldHiResl", "can:bus1:0x7cc4c289/0");
        refs.put("CellUMax", "can:bus2:0x5764695a/0");
        refs.put("CellUMin", "can:bus2:0x71177db5/0");
        refs.put("ChrgLidAcSts", "can:bus2:0x4f4f6a21/0");
        refs.put("ChrgLidDCorAcDcSts", "can:bus1:0x7b89faac/0");
        refs.put("DCChaPwrAct", "can:bus2:0x6d34e8e0/0");
        refs.put("DCChrgSt", "can:bus2:0x4359d462/0");
        refs.put("DCChrgnHndlSts", "can:bus2:0x76a94bbc/0");
        refs.put("DcDcActvd", "can:bus2:0x5b64c06d/0");
        refs.put("DchaIAct", "can:bus2:0x291f3a78/0");
        refs.put("DchaUAct", "can:bus2:0x31513d90/0");
        refs.put("DischrgPwrExceedFlt", "can:bus2:0x1778eba/0");
        refs.put("DischrgPwrExceedWarn", "can:bus2:0x48d89fdf/0");
        refs.put("DispHvBattLvlOfChrg", "can:bus2:0x1a2cc558/0");
        refs.put("DstEstimdToEmptyForDrvgElecIndcdDstToEmpty", "can:bus1:0x6acf52f8/0");
        refs.put("DstEstimdToEmptyForTarSoc1", "can:bus1:0x38c13f3d/0");
        refs.put("ElecMot2IDc", "can:bus1:0x265303e/0");
        refs.put("ElecMot2UDc", "can:bus1:0x770d3b92/0");
        refs.put("EngNSafeEngN", "can:bus2:0x4be1828c/0");
        refs.put("HvBattCap", "can:bus2:0x3ac9ec9/0");
        refs.put("HvBattCellTNr", "can:bus2:0x67180c01/0");
        refs.put("HvBattChrgnTiEstimd", "can:bus2:0x76533868/0");
        refs.put("HvBattEgyAvlChrg1", "can:bus2:0x794b6105/0");
        refs.put("HvBattEgyAvlDcha1", "can:bus2:0x10fb519c/0");
        refs.put("HvBattEgyCdn", "can:bus2:0x32515420/0");
        refs.put("HvBattPwrCdn", "can:bus2:0x7331778e/0");
        refs.put("HvBattFullChrgCaution", "can:bus2:0x5d8de39a/0");
        refs.put("HvBattIDc1", "can:bus2:0x2ab053d4/0");
        refs.put("HvBattSoc", "can:bus2:0x37c7f27e/0");
        refs.put("HvBattSocLimMax", "can:bus2:0x7f9f8765/0");
        refs.put("HvBattSocLimMin", "can:bus2:0x4e6d0f58/0");
        refs.put("HvBattTAvg", "can:bus2:0x6991da0b/0");
        refs.put("HvBattTMax", "can:bus2:0x784e201a/0");
        refs.put("HvBattTMin", "can:bus2:0x4a5c3dae/0");
        refs.put("HvBattUDc", "can:bus2:0x18e1cd6c/0");
        refs.put("HvBattVoltMaxSerlNr", "can:bus2:0x75611ad8/0");
        refs.put("HvConvPwrAct", "can:bus1:0x9368ba6/0");
        refs.put("HvSysRlyStsHvSysRlySts", "can:bus2:0x6b1f84a1/0");
        refs.put("IDcDcActHiSide", "can:bus2:0x70ce3d99/0");
        refs.put("IDcDcActLoSideIDcDcActLoSide", "can:bus2:0x1b2f0794/0");
        refs.put("IsgIDc", "can:bus1:0x592c1d9a/0");
        refs.put("IsgUDc", "can:bus2:0x59e771fb/0");
        refs.put("OnBdChrgrHndlSts1", "can:bus2:0x5f9c6ba/0");
        refs.put("OnBdChrgrIAct", "can:bus2:0xc1c16cb/0");
        refs.put("OnBdChrgrSt", "can:bus2:0x24189767/0");
        refs.put("OnBdChrgrUAct", "can:bus2:0x6877dfff/0");
        refs.put("PrpsnHvBattUsgOfChrgTarSOC", "can:bus1:0x629e4fe2/0");
        refs.put("ShowTypOfDTESet", "can:bus1:0x2464b5c0/0");
        refs.put("ThmEgyDistbn", "can:bus1:0x2d5f4d6f/0");
        refs.put("TotChrgCap", "can:bus2:0x4fb37ad4/0");
        refs.put("TotChrgEgy", "can:bus2:0x6ebdc01a/0");
        refs.put("TotDchaCap", "can:bus2:0x1c9cea94/0");
        refs.put("TotDchaEgy", "can:bus2:0x1e05e553/0");
        refs.put("TotDstTrvld", "can:bus1:0x2bbd6616/0");
        refs.put("TotSingleChrgEgy", "can:bus2:0x5494a271/0");
        refs.put("VehBattUSysU", "can:bus4:0x37b3fa83/0");
        refs.put("VehSpdLgtA", "can:bus4:0x6d6a961d/0");
        refs.put("WhlMotSysIdc", "can:bus2:0x58e09378/0");
        refs.put("WhlMotSysUdc", "can:bus2:0x3ac890a2/0");
        refs.put("ClimaPwrCns", "can:bus1:0x73cc5799/0");
        refs.put("HvBattClimaPwr", "can:bus2:0x7ff7efc0/0");
        return Collections.unmodifiableMap(refs);
    }

    private static Map<String, String> p145CanReferences() {
        // All 54 retained references were independently matched against the 2025 P145 export.
        Map<String, String> refs = new LinkedHashMap<>(CAN_REFERENCES);
        // P145's two 2.5.0 OEM catalogs and both real-car exports contain these separate climate signals too.
        refs.remove("DischrgPwrExceedFlt"); // absent from this car, not a reported zero
        refs.remove("ElecMot2IDc"); // not yet drive-verified on bare P145
        refs.remove("ElecMot2UDc");
        refs.put("DstToEmptyIndcdDstToEmpty", "can:bus1:0x2a62e452/0");
        refs.put("TotDstToEmptyDstToEmpty", "can:bus1:0x7c314ca2/0");
        refs.put("PercOfFuLvlIndcn", "can:bus1:0x2776e1e3/0");
        refs.put("FuLvlIndcdFuLvlValFromFuTbl", "can:bus1:0x659c2e59/0");
        refs.put("DstEstimdToEmptyForDrvgElecPred", "can:bus1:0x60f44b2a/0");
        return Collections.unmodifiableMap(refs);
    }

    static String canReference(String name, boolean adaptApiCluster) {
        return (adaptApiCluster ? CAN_REFERENCES : P145_CAN_REFERENCES).get(name);
    }

    static boolean canNameMatches(String reference, String name) {
        return reference.equals(canReference(name, VehicleProfile.hasAdaptApiHybridCluster()));
    }

    static double canonicalValue(int key, String source, double value) {
        // P145 CAPI FUEL_LEVEL is mL; the independently matching APVP / CAN display volume is already L.
        return key == FUEL_LITERS && EvccApiProtocol.Source.CAPI.equals(source) ? value / 1000.0 : value;
    }

    static boolean nativeFuelKey(int key) {
        return key == FUEL_LITERS || key == VehicleBatteryReader.FUEL_RANGE_KM
                || key == VehicleBatteryReader.FUEL_PERCENT || key == VehicleBatteryReader.RANGE_KM;
    }

    static boolean supported(int key) {
        // The 30 % PrpsnHvBattUsgOfChrgTarSOC is the HYBRID_FUNC_BATTERY_SOC hold target, not plug charging.
        // BattCpEstimdRaw belongs to the low-voltage battery; neither it nor TotDrvPwrAct has a verified HV use.
        return key != CarSignals.EV_BATTERY_LEVEL && key != CHARGE_TARGET && key != DRIVE_ETA
                && key != VehicleBatteryReader.BATT_CAP_ESTIMD && key != VehicleBatteryReader.TOT_DRIVE_PWR;
    }

    static boolean valid(int key, double value) {
        if (!supported(key) || !Double.isFinite(value)) return false;
        switch (key) {
            case CHARGE_ETA: return whole(value, 0, 2046); // 0x7ff = unavailable, agrees with AdaptAPI -1
            case HOLD_SOC: return value >= 0 && value <= 100;
            case CLIMATE_POWER_W: return whole(value, 0, 2046);
            case BATTERY_CLIMATE_POWER_W: return value >= 0 && value <= 204600 && value % 100 == 0;
            case VehicleBatteryReader.CABIN_EGY_DISTBN_W:
            case VehicleBatteryReader.BATT_THM_EGY_DISTBN_W: return whole(value, 0, 20440); // 10-bit 20 W steps; 1023 = 20460 invalid
            case ApvpBatteryStream.WHL_MOT_V: return value >= 0 && value <= 511.5; // 11-bit * 0.25 V; 0x7ff = 511.75 invalid
            case ApvpBatteryStream.WHL_MOT_A: return value >= -818.8 && value <= 818.8; // 14-bit * 0.1 - 818.8 A; 0x3fff invalid
            case FUEL_LITERS: return value >= 0 && value <= 200;
            case VehicleBatteryReader.DCDC_ACTIVE: return whole(value, 0, 1);
            case VehicleBatteryReader.DC_CHARGE_STATE: return whole(value, 0, 13); // 12 Supercharging, 13 SuperchargingEnd
            case 306185799: return whole(value, 0, 12); // OnBdChrgrSt: 10 Shutdown is not charging
            case 306185797: return whole(value, 0, 10); // only 1..3 are AC handles; 11..13 reserved
            case 306185645: return whole(value, 0, 5); // DCChrgnHndlSts: 4 init, 5 fault
            case 308282952: return value >= 0 && value <= 1000; // OBC volts
            case 308282950: return value >= 0 && value <= 1000; // OBC amps
            case 308282946: return value >= 0 && value <= 300; // V2L volts
            case 308282944: return value >= 0 && value <= 100; // V2L amps
            case 308282806: return value >= 0 && value <= 300; // completed/current session kWh, not pack Wh
            case 306185663: return whole(value, 1, VehicleProfile.MAX_CELLS);
            case ApvpBatteryStream.SENSOR_COUNT:
            case ApvpBatteryStream.CELL_T_SENSOR: return whole(value, 1, VehicleProfile.MAX_SENSORS);
            default: return true; // Physical bounds are additionally enforced by each canonical reader.
        }
    }

    private static boolean whole(double value, double low, double high) {
        return value >= low && value <= high && value == Math.rint(value);
    }
}
