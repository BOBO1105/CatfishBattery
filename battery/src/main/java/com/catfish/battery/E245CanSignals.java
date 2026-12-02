package com.catfish.battery;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import com.catfish.battery.NativeCanSignals.Entry;

/** Original E245/EX5 definitions, unchanged. Different odometer layouts remain explicitly selected. */
final class E245CanSignals {
    static Map<Integer, Entry> entries(boolean zcu2Frame3f) {
        Map<Integer, Entry> out = new LinkedHashMap<>();
        out.put(EvccApiChannel.CAN_ENERGY_LEFT, new Entry(EvccApiChannel.CAN_ENERGY_LEFT, CanSpiDecoder.HV_BATT_EGY_AVL_DCHA, 0, 163800));
        out.put(EvccApiChannel.CAN_ROOM_WH, new Entry(EvccApiChannel.CAN_ROOM_WH, CanSpiDecoder.HV_BATT_EGY_AVL_CHRG, 0, 163800));
        out.put(EvccApiChannel.CAN_SOH_PCT, new Entry(EvccApiChannel.CAN_SOH_PCT, CanSpiDecoder.HV_BATT_EGY_CDN, .1, 100));
        out.put(EvccApiChannel.CAN_SOC_MIN, new Entry(EvccApiChannel.CAN_SOC_MIN, CanSpiDecoder.HV_BATT_SOC_LIM_MIN, 0, 20));
        out.put(EvccApiChannel.CAN_SOC_MAX, new Entry(EvccApiChannel.CAN_SOC_MAX, CanSpiDecoder.HV_BATT_SOC_LIM_MAX, 80, 100));
        out.put(VehicleBatteryReader.SOC_APVP, new Entry(VehicleBatteryReader.SOC_APVP, CanSpiDecoder.HV_BATT_SOC, 0, 100));
        out.put(VehicleBatteryReader.HV_BATT_CAP, new Entry(VehicleBatteryReader.HV_BATT_CAP, CanSpiDecoder.HV_BATT_CAP, 1, 1000));
        out.put(VehicleBatteryReader.BATT_VOLTAGE_V, new Entry(VehicleBatteryReader.BATT_VOLTAGE_V, CanSpiDecoder.HV_BATT_U_DC, 1, 1000));
        out.put(VehicleBatteryReader.BATT_CURRENT_A, new Entry(VehicleBatteryReader.BATT_CURRENT_A, CanSpiDecoder.HV_BATT_I_DC, -1000, 1000));
        out.put(ApvpBatteryStream.CELL_U_MAX, new Entry(ApvpBatteryStream.CELL_U_MAX, CanSpiDecoder.CELL_U_MAX, 2, 5));
        out.put(ApvpBatteryStream.CELL_U_MIN, new Entry(ApvpBatteryStream.CELL_U_MIN, CanSpiDecoder.CELL_U_MIN, 2, 5));
        out.put(VehicleBatteryReader.HV_TEMP_AVG_C, new Entry(VehicleBatteryReader.HV_TEMP_AVG_C, CanSpiDecoder.HV_BATT_T_AVG, -40, 120));
        out.put(VehicleBatteryReader.HV_TEMP_MAX_C, new Entry(VehicleBatteryReader.HV_TEMP_MAX_C, CanSpiDecoder.HV_BATT_T_MAX, -40, 120));
        out.put(VehicleBatteryReader.HV_TEMP_MIN_C, new Entry(VehicleBatteryReader.HV_TEMP_MIN_C, CanSpiDecoder.HV_BATT_T_MIN, -40, 120));
        out.put(EvccApiChannel.CAN_ODOMETER, new Entry(EvccApiChannel.CAN_ODOMETER, CanSpiDecoder.ODOMETER, .1, 1999999));
        // A snapshot may omit the preferred frame. Preserve TotDstTrvld before connectivity backup.
        CanSpiDecoder.Signal primary = zcu2Frame3f ? CanSpiDecoder.ODOMETER_TOT_ZCU2_3F : CanSpiDecoder.ODOMETER_TOT;
        out.put(EvccApiChannel.CAN_ODOMETER_HIRES, new Entry(EvccApiChannel.CAN_ODOMETER_HIRES, primary, .1, 1999999));
        out.put(ODOMETER_BACKUP, new Entry(ODOMETER_BACKUP, CanSpiDecoder.ODOMETER_HIRES, .1, 1999999));
        return Collections.unmodifiableMap(out);
    }
    static final int ODOMETER_BACKUP = 0x7F030001;
    private E245CanSignals() { }
}
