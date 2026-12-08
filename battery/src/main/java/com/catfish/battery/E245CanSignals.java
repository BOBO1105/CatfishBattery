package com.catfish.battery;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import com.catfish.battery.NativeCanSignals.Entry;

/** Existing E245/EX5 energy, SOH, SOC window, history temperature and odometer reads only.
 * Sharing the receiver must not extend raw scalar coverage on models whose native layout is still unverified.
 * Original constants and route-specific odometer selection remain unchanged. */
final class E245CanSignals {
    static Map<Integer, Entry> entries(boolean zcu2Frame3f) {
        Map<Integer, Entry> out = new LinkedHashMap<>();
        out.put(EvccApiChannel.CAN_ENERGY_LEFT, new Entry(EvccApiChannel.CAN_ENERGY_LEFT, CanSpiDecoder.HV_BATT_EGY_AVL_DCHA, 0, 163800));
        out.put(EvccApiChannel.CAN_ROOM_WH, new Entry(EvccApiChannel.CAN_ROOM_WH, CanSpiDecoder.HV_BATT_EGY_AVL_CHRG, 0, 163800));
        out.put(EvccApiChannel.CAN_SOH_PCT, new Entry(EvccApiChannel.CAN_SOH_PCT, CanSpiDecoder.HV_BATT_EGY_CDN, .1, 100));
        out.put(EvccApiChannel.CAN_SOH_POWER_PCT, new Entry(EvccApiChannel.CAN_SOH_POWER_PCT, CanSpiDecoder.HV_BATT_PWR_CDN, .1, 100));
        out.put(EvccApiChannel.CAN_TOT_CHRG_CAP_AH, new Entry(EvccApiChannel.CAN_TOT_CHRG_CAP_AH, CanSpiDecoder.TOT_CHRG_CAP, 1, 20_000_000));
        out.put(EvccApiChannel.CAN_TOT_DCHA_CAP_AH, new Entry(EvccApiChannel.CAN_TOT_DCHA_CAP_AH, CanSpiDecoder.TOT_DCHA_CAP, 1, 20_000_000));
        out.put(EvccApiChannel.CAN_TOT_CHRG_EGY_WH, new Entry(EvccApiChannel.CAN_TOT_CHRG_EGY_WH, CanSpiDecoder.TOT_CHRG_EGY, 1, 1_000_000_000));
        out.put(EvccApiChannel.CAN_TOT_DCHA_EGY_WH, new Entry(EvccApiChannel.CAN_TOT_DCHA_EGY_WH, CanSpiDecoder.TOT_DCHA_EGY, 1, 1_000_000_000));
        out.put(EvccApiChannel.CAN_SOC_MIN, new Entry(EvccApiChannel.CAN_SOC_MIN, CanSpiDecoder.HV_BATT_SOC_LIM_MIN, 0, 20));
        out.put(EvccApiChannel.CAN_SOC_MAX, new Entry(EvccApiChannel.CAN_SOC_MAX, CanSpiDecoder.HV_BATT_SOC_LIM_MAX, 80, 100));
        out.put(VehicleBatteryReader.HV_TEMP_AVG_C, new Entry(VehicleBatteryReader.HV_TEMP_AVG_C, CanSpiDecoder.HV_BATT_T_AVG, -40, 120));
        out.put(EvccApiChannel.CAN_ODOMETER, new Entry(EvccApiChannel.CAN_ODOMETER, CanSpiDecoder.ODOMETER, .1, 1999999));
        // A snapshot may omit the preferred frame. Preserve TotDstTrvld before connectivity backup.
        CanSpiDecoder.Signal primary = zcu2Frame3f ? CanSpiDecoder.ODOMETER_TOT_ZCU2_3F : CanSpiDecoder.ODOMETER_TOT;
        out.put(EvccApiChannel.CAN_ODOMETER_HIRES, new Entry(EvccApiChannel.CAN_ODOMETER_HIRES, primary, .1, 1999999));
        out.put(ODOMETER_BACKUP, new Entry(ODOMETER_BACKUP, CanSpiDecoder.ODOMETER_HIRES, .1, 1999999));
        return Collections.unmodifiableMap(out);
    }
    static final int ODOMETER_BACKUP = 0x7F050001;
    private E245CanSignals() { }
}
