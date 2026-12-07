package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;

/**
 * Pure-JVM decoded snapshot of one read-only DoIP/UDS (0x22) checkup in Park.
 * All fields stay NaN / null / -1 when a vehicle or ECU does not report that DID so unsupported models keep their
 * original UI unchanged.
 */
final class DoipSnapshot {
    /** Freshness window for replacing live dynamic CAN/APVP readings while still parked. */
    static final long LIVE_FUSION_MAX_AGE_MS = 180_000L;

    final long timestampMs;
    final int respondedCount;

    // BECM (0x1635)
    final double sohPct;             // 496D: 0.01 %
    final int[] cellVoltagesMv;      // 4B2B: active cell voltages in mV (1..N, null if absent)
    final double[] packTempsC;       // 4B2C: active pack temperature sensors in 0.01 °C (null if absent)
    final int cellStateSlots;        // 4B2D: active cell status slots
    final int cellStateNonDefault;   // 4B2D: slots differing from modal value
    final int cellStateModalRaw;     // 4B2D: modal raw u16 (e.g. 0x3002), -1 if absent
    final double cellSocMaxPct;      // 495E: max cell SOC (%)
    final double cellSocMinPct;      // 495F: min cell SOC (%)
    final double cellSocAvgPct;      // 4960: avg cell SOC (%)
    final double energyLeftWh;       // 4A23: remaining discharge energy (1 Wh)
    final double energyRoomWh;       // 49F6: available charge room energy (20 Wh)
    final double packVoltageV;       // 4803: pack voltage (0.01 V)
    final double cellVoltageSumV;    // 497C: sum of cell voltages (0.01 V)
    final double chargeLimitKw;      // 489C: charge power limit (kW)
    final double dischargeLimitKw;   // 489E: discharge power limit (kW)
    final double estCapacityAh;      // 4947: aged estimated capacity 1 (0.01 Ah)
    final double estCapacity2Ah;     // EE02: aged estimated capacity 2 (0.01 Ah)
    final double battCoolantInC;     // 4804: HV battery coolant inlet temp (°C)
    final int warmUpCycles;          // F430: OBD-II warm-up cycles (-1 if absent)
    final String becmSwPart;         // F1AA: BECM software part number

    // CDD (0x1650)
    final double dcdcLvVoltageV;     // EE04: DCDC LV output voltage (0.1 V)
    final double dcdcLvCurrentA;     // EE06: DCDC LV output current (0.1 A)
    final double dcdcHvPowerW;       // EE09: DCDC HV input power (1 W)
    final double dcdcPcbTempC;       // EE07: DCDC PCB temp (°C)
    final double obcTempC;           // EE1F: OBC module temp (°C)
    final double acInletTemp1C;      // EE22[0]: AC charge inlet temp 1 (°C)
    final double acInletTemp2C;      // EE22[1]: AC charge inlet temp 2 (°C)
    final double acCcResistanceOhm;  // EE12: AC charge gun CC resistance (Ohm)
    final double obcAvailPowerW;     // EE1C: OBC available power (W)

    // ZCUDM (0x1D01) — 12 V battery health & mode transition log
    final double lvQuiescentMa;      // 4025: 12 V static quiescent current (mA)
    final double lvCurrentA;         // 4090: 12 V live current (A)
    final double lvTempC;            // 4029: 12 V battery temp (0.5 °C)
    final int lvServiceDays;         // 4027: 12 V days in service (-1 if absent)
    final double lvCapacityAh;       // 40CC: 12 V estimated capacity (Ah)
    final double lvRelCapacityCn;    // 40B0: 12 V relative capacity (Cn)
    final double lvChargeCycles;     // 40CE: 12 V charge cycles (Cn)
    final double lvConvDischargeCycles;   // 4026: convenience discharge cycles (Cn)
    final double lvDriveDischargeCycles;  // 40CF: driving discharge cycles (Cn)
    final double lvQuiescentCycles;       // 40D0: quiescent discharge cycles (Cn)
    final String modeTransitionSummary;   // 4262: latest transition summary (e.g. "01→06, 03→0A, ...")

    // XCU (0x1612) & BCM (0x1D81) — thermal loops & ambient
    final double hvCoolantTempHiResC; // 1612/EE1F: HV battery coolant temp (0.1 °C)
    final double hvCoolantOutletC;    // 1612/4990: HV battery coolant outlet/pump temp (°C)
    final double edriveCoolantC;      // 1612/4A34: e-drive / chiller coolant temp (0.1 °C)
    final double hvCoolingExtC;       // 1612/EE46: HV cooling module external temp (0.01 °C)
    final double ambientTempC;        // 1D81/DD05: exterior ambient temp (0.1 °C)

    private DoipSnapshot(Builder b) {
        timestampMs = b.timestampMs;
        respondedCount = b.respondedCount;
        sohPct = b.sohPct;
        cellVoltagesMv = b.cellVoltagesMv;
        packTempsC = b.packTempsC;
        cellStateSlots = b.cellStateSlots;
        cellStateNonDefault = b.cellStateNonDefault;
        cellStateModalRaw = b.cellStateModalRaw;
        cellSocMaxPct = b.cellSocMaxPct;
        cellSocMinPct = b.cellSocMinPct;
        cellSocAvgPct = b.cellSocAvgPct;
        energyLeftWh = b.energyLeftWh;
        energyRoomWh = b.energyRoomWh;
        packVoltageV = b.packVoltageV;
        cellVoltageSumV = b.cellVoltageSumV;
        chargeLimitKw = b.chargeLimitKw;
        dischargeLimitKw = b.dischargeLimitKw;
        estCapacityAh = b.estCapacityAh;
        estCapacity2Ah = b.estCapacity2Ah;
        battCoolantInC = b.battCoolantInC;
        warmUpCycles = b.warmUpCycles;
        becmSwPart = b.becmSwPart;
        dcdcLvVoltageV = b.dcdcLvVoltageV;
        dcdcLvCurrentA = b.dcdcLvCurrentA;
        dcdcHvPowerW = b.dcdcHvPowerW;
        dcdcPcbTempC = b.dcdcPcbTempC;
        obcTempC = b.obcTempC;
        acInletTemp1C = b.acInletTemp1C;
        acInletTemp2C = b.acInletTemp2C;
        acCcResistanceOhm = b.acCcResistanceOhm;
        obcAvailPowerW = b.obcAvailPowerW;
        lvQuiescentMa = b.lvQuiescentMa;
        lvCurrentA = b.lvCurrentA;
        lvTempC = b.lvTempC;
        lvServiceDays = b.lvServiceDays;
        lvCapacityAh = b.lvCapacityAh;
        lvRelCapacityCn = b.lvRelCapacityCn;
        lvChargeCycles = b.lvChargeCycles;
        lvConvDischargeCycles = b.lvConvDischargeCycles;
        lvDriveDischargeCycles = b.lvDriveDischargeCycles;
        lvQuiescentCycles = b.lvQuiescentCycles;
        modeTransitionSummary = b.modeTransitionSummary;
        hvCoolantTempHiResC = b.hvCoolantTempHiResC;
        hvCoolantOutletC = b.hvCoolantOutletC;
        edriveCoolantC = b.edriveCoolantC;
        hvCoolingExtC = b.hvCoolingExtC;
        ambientTempC = b.ambientTempC;
    }

    boolean hasAny() {
        return respondedCount > 0 || Double.isFinite(sohPct) || Double.isFinite(cellSocMaxPct)
                || Double.isFinite(lvTempC) || Double.isFinite(dcdcHvPowerW) || Double.isFinite(ambientTempC);
    }

    boolean hasDeepHealthMetrics() {
        return Double.isFinite(cellSocMaxPct) || Double.isFinite(estCapacityAh) || Double.isFinite(lvTempC)
                || Double.isFinite(dcdcPcbTempC) || Double.isFinite(hvCoolantTempHiResC) || Double.isFinite(dischargeLimitKw);
    }

    boolean isFreshForLiveFusion(long nowMs, boolean parked) {
        return parked && timestampMs > 0 && nowMs >= timestampMs && (nowMs - timestampMs) <= LIVE_FUSION_MAX_AGE_MS;
    }

    double cellSocSpreadPct() {
        return Double.isFinite(cellSocMaxPct) && Double.isFinite(cellSocMinPct) && cellSocMaxPct >= cellSocMinPct
                ? cellSocMaxPct - cellSocMinPct : Double.NaN;
    }

    static final class Builder {
        final long timestampMs;
        int respondedCount;
        double sohPct = Double.NaN;
        int[] cellVoltagesMv;
        double[] packTempsC;
        int cellStateSlots = -1, cellStateNonDefault = -1, cellStateModalRaw = -1;
        double cellSocMaxPct = Double.NaN, cellSocMinPct = Double.NaN, cellSocAvgPct = Double.NaN;
        double energyLeftWh = Double.NaN, energyRoomWh = Double.NaN;
        double packVoltageV = Double.NaN, cellVoltageSumV = Double.NaN;
        double chargeLimitKw = Double.NaN, dischargeLimitKw = Double.NaN;
        double estCapacityAh = Double.NaN, estCapacity2Ah = Double.NaN;
        double battCoolantInC = Double.NaN;
        int warmUpCycles = -1;
        String becmSwPart = "";
        double dcdcLvVoltageV = Double.NaN, dcdcLvCurrentA = Double.NaN, dcdcHvPowerW = Double.NaN;
        double dcdcPcbTempC = Double.NaN, obcTempC = Double.NaN;
        double acInletTemp1C = Double.NaN, acInletTemp2C = Double.NaN;
        double acCcResistanceOhm = Double.NaN, obcAvailPowerW = Double.NaN;
        double lvQuiescentMa = Double.NaN, lvCurrentA = Double.NaN, lvTempC = Double.NaN;
        int lvServiceDays = -1;
        double lvCapacityAh = Double.NaN, lvRelCapacityCn = Double.NaN;
        double lvChargeCycles = Double.NaN, lvConvDischargeCycles = Double.NaN;
        double lvDriveDischargeCycles = Double.NaN, lvQuiescentCycles = Double.NaN;
        String modeTransitionSummary = "";
        double hvCoolantTempHiResC = Double.NaN, hvCoolantOutletC = Double.NaN;
        double edriveCoolantC = Double.NaN, hvCoolingExtC = Double.NaN, ambientTempC = Double.NaN;

        Builder(long timestampMs) { this.timestampMs = timestampMs; }

        /** Decode one positive UDS 0x62 reply (including 3-byte 62 HI LO header). Returns true if valid. */
        boolean acceptReply(char ecu, int expectedDid, byte[] reply) {
            if (reply == null || reply.length < 4 || (reply[0] & 0xFF) != 0x62) return false;
            int did = ((reply[1] & 0xFF) << 8) | (reply[2] & 0xFF);
            if (did != expectedDid) return false;
            int len = reply.length - 3;
            boolean ok = false;
            if (ecu == UdsPolicy.BECM) ok = decodeBecm(did, reply, 3, len);
            else if (ecu == UdsPolicy.CDD) ok = decodeCdd(did, reply, 3, len);
            else if (ecu == UdsPolicy.ZCUDM) ok = decodeZcudm(did, reply, 3, len);
            else if (ecu == UdsPolicy.XCU) ok = decodeXcu(did, reply, 3, len);
            else if (ecu == UdsPolicy.BCM) ok = decodeBcm(did, reply, 3, len);
            if (ok) respondedCount++;
            return ok;
        }

        private boolean decodeBecm(int did, byte[] b, int o, int len) {
            switch (did) {
                case 0x496D: {
                    double v = BecmSoh.decode(b);
                    if (Double.isFinite(v)) { sohPct = v; return true; }
                    return false;
                }
                case 0x4B2B: {
                    int[] mv = decodeCellsMv(b, o, len);
                    if (mv != null) { cellVoltagesMv = mv; return true; }
                    return false;
                }
                case 0x4B2C: {
                    double[] tc = decodePackTempsC(b, o, len);
                    if (tc != null) { packTempsC = tc; return true; }
                    return false;
                }
                case 0x4B2D: {
                    int[] stats = decodeCellStateSlots(b, o, len);
                    if (stats != null) {
                        cellStateSlots = stats[0];
                        cellStateNonDefault = stats[1];
                        cellStateModalRaw = stats[2];
                        return true;
                    }
                    return false;
                }
                case 0x495E: return setRange(u32(b, o, len) / 1_000_000d, 0, 100, v -> cellSocMaxPct = v);
                case 0x495F: return setRange(u32(b, o, len) / 1_000_000d, 0, 100, v -> cellSocMinPct = v);
                case 0x4960: return setRange(u32(b, o, len) / 1_000_000d, 0, 100, v -> cellSocAvgPct = v);
                case 0x4A23: return setRange(u16(b, o, len), 0, 200_000, v -> energyLeftWh = v);
                case 0x49F6: return setRange(u16(b, o, len) * 20d, 0, 200_000, v -> energyRoomWh = v);
                case 0x4803: return setRange(u16(b, o, len) / 100d, 100, 1000, v -> packVoltageV = v);
                case 0x497C: return setRange(u16(b, o, len) / 100d, 100, 1000, v -> cellVoltageSumV = v);
                case 0x489C: return setRange(u32(b, o, len) / 1000d, 0, 1000, v -> chargeLimitKw = v);
                case 0x489E: return setRange(u32(b, o, len) / 1000d, 0, 1000, v -> dischargeLimitKw = v);
                case 0x4947: return setRange(u16(b, o, len) / 100d, 10, 500, v -> estCapacityAh = v);
                case 0xEE02: return setRange(u16(b, o, len) / 100d, 10, 500, v -> estCapacity2Ah = v);
                case 0x4804: return setRange(u8(b, o, len) - 50d, -45, 125, v -> battCoolantInC = v);
                case 0xF430: {
                    double v = u8(b, o, len);
                    if (Double.isFinite(v)) { warmUpCycles = (int) v; return true; }
                    return false;
                }
                case 0xF1AA: {
                    String part = decodeGeelyPart(b, o, len);
                    if (!part.isEmpty()) { becmSwPart = part; return true; }
                    return false;
                }
                default: return false;
            }
        }

        private boolean decodeCdd(int did, byte[] b, int o, int len) {
            switch (did) {
                case 0xEE04: return setRange(u8(b, o, len) / 10d, 6, 20, v -> dcdcLvVoltageV = v);
                case 0xEE06: return setRange(u16(b, o, len) / 10d, 0, 400, v -> dcdcLvCurrentA = v);
                case 0xEE09: return setRange(u16(b, o, len), 0, 10_000, v -> dcdcHvPowerW = v);
                case 0xEE07: return setRange(u8(b, o, len) - 40d, -40, 150, v -> dcdcPcbTempC = v);
                case 0xEE1F: return setRange(u8(b, o, len) - 40d, -40, 150, v -> obcTempC = v);
                case 0xEE22: {
                    if (len != 2) return false;
                    double t1 = (b[o] & 0xFF) - 40d, t2 = (b[o + 1] & 0xFF) - 40d;
                    if (t1 < -40 || t1 > 150 || t2 < -40 || t2 > 150) return false;
                    acInletTemp1C = t1;
                    acInletTemp2C = t2;
                    return true;
                }
                case 0xEE12: return setRange(u16(b, o, len), 0, 20_000, v -> acCcResistanceOhm = v);
                case 0xEE1C: return setRange(u16(b, o, len), 0, 30_000, v -> obcAvailPowerW = v);
                default: return false;
            }
        }

        private boolean decodeZcudm(int did, byte[] b, int o, int len) {
            switch (did) {
                case 0x4025: return setRange(u16(b, o, len) - 511d, -511, 5000, v -> lvQuiescentMa = v);
                case 0x4090: return setRange(u16(b, o, len) / 64d - 512d, -512, 512, v -> lvCurrentA = v);
                case 0x4029: return setRange(u16(b, o, len) * 0.5d - 128d, -50, 120, v -> lvTempC = v);
                case 0x4027: {
                    double v = u16(b, o, len);
                    if (Double.isFinite(v) && v >= 0 && v <= 20_000) { lvServiceDays = (int) v; return true; }
                    return false;
                }
                case 0x40CC: return setRange(u8(b, o, len), 1, 200, v -> lvCapacityAh = v);
                case 0x40B0: return setRange(u8(b, o, len) * 0.01d, 0, 2.5, v -> lvRelCapacityCn = v);
                case 0x40CE: return setRange(u16(b, o, len) * 0.05d, 0, 3000, v -> lvChargeCycles = v);
                case 0x4026: return setRange(u16(b, o, len) * 0.05d, 0, 3000, v -> lvConvDischargeCycles = v);
                case 0x40CF: return setRange(u16(b, o, len) * 0.05d, 0, 3000, v -> lvDriveDischargeCycles = v);
                case 0x40D0: return setRange(u16(b, o, len) / 64d, 0, 1024, v -> lvQuiescentCycles = v);
                case 0x4262: {
                    String s = decodeModeLog(b, o, len);
                    if (!s.isEmpty()) { modeTransitionSummary = s; return true; }
                    return false;
                }
                default: return false;
            }
        }

        private boolean decodeXcu(int did, byte[] b, int o, int len) {
            switch (did) {
                case 0xEE1F: return setRange(u16(b, o, len) * 0.1d - 60d, -50, 125, v -> hvCoolantTempHiResC = v);
                case 0x4990: return setRange(u8(b, o, len) - 50d, -45, 125, v -> hvCoolantOutletC = v);
                case 0x4A34: return setRange(u32(b, o, len) * 0.1d - 40d, -40, 150, v -> edriveCoolantC = v);
                case 0xEE46: return setRange(u16(b, o, len) / 100d - 50d, -50, 125, v -> hvCoolingExtC = v);
                default: return false;
            }
        }

        private boolean decodeBcm(int did, byte[] b, int o, int len) {
            if (did == 0xDD05) return setRange(u16(b, o, len) * 0.1d - 70d, -50, 85, v -> ambientTempC = v);
            return false;
        }

        DoipSnapshot build() { return new DoipSnapshot(this); }
    }

    private interface DoubleSetter { void set(double v); }

    private static boolean setRange(double v, double lo, double hi, DoubleSetter setter) {
        if (!Double.isFinite(v) || v < lo || v > hi) return false;
        setter.set(v);
        return true;
    }

    private static double u8(byte[] b, int o, int len) {
        return len == 1 ? (b[o] & 0xFF) : Double.NaN;
    }

    private static double u16(byte[] b, int o, int len) {
        if (len != 2) return Double.NaN;
        return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF);
    }

    private static double u32(byte[] b, int o, int len) {
        if (len != 4) return Double.NaN;
        return (((long) (b[o] & 0xFF) << 24) | ((long) (b[o + 1] & 0xFF) << 16)
                | ((long) (b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF));
    }

    /** 4B2B: 250 big-endian u16 slots in mV; leading active cells are 2000..5000 mV, trailing unused slots are 0. */
    static int[] decodeCellsMv(byte[] b, int o, int len) {
        if (len < 20 || (len & 1) != 0) return null;
        int slots = len / 2;
        int active = 0;
        for (int i = 0; i < slots; i++) {
            int mv = ((b[o + i * 2] & 0xFF) << 8) | (b[o + i * 2 + 1] & 0xFF);
            if (mv >= 2000 && mv <= 5000) active = i + 1;
            else if (mv == 0 && active > 0) break;
        }
        if (active < 10) return null;
        int[] out = new int[active];
        for (int i = 0; i < active; i++) {
            int mv = ((b[o + i * 2] & 0xFF) << 8) | (b[o + i * 2 + 1] & 0xFF);
            if (mv < 2000 || mv > 5000) return null;
            out[i] = mv;
        }
        return out;
    }

    /** 4B2C: 60 big-endian u16 slots, value = u16 / 100 - 50 °C; trailing unused slots are 0 or 0xFFFF. */
    static double[] decodePackTempsC(byte[] b, int o, int len) {
        if (len < 4 || (len & 1) != 0) return null;
        int slots = len / 2;
        int active = 0;
        for (int i = 0; i < slots; i++) {
            int raw = ((b[o + i * 2] & 0xFF) << 8) | (b[o + i * 2 + 1] & 0xFF);
            if (raw > 0 && raw < 0xFFFF) {
                double c = raw / 100d - 50d;
                if (c >= -40 && c <= 120) active = i + 1;
            } else if (active > 0) break;
        }
        if (active < 2) return null;
        double[] out = new double[active];
        for (int i = 0; i < active; i++) {
            int raw = ((b[o + i * 2] & 0xFF) << 8) | (b[o + i * 2 + 1] & 0xFF);
            double c = raw / 100d - 50d;
            if (raw <= 0 || raw >= 0xFFFF || c < -40 || c > 120) return null;
            out[i] = Math.round(c * 100d) / 100d;
        }
        return out;
    }

    /** 4B2D: 250 u16 slots; returns {activeSlots, nonDefaultCount, modalRaw} or null. */
    static int[] decodeCellStateSlots(byte[] b, int o, int len) {
        if (len < 20 || (len & 1) != 0) return null;
        int slots = len / 2;
        int active = 0;
        for (int i = 0; i < slots; i++) {
            int v = ((b[o + i * 2] & 0xFF) << 8) | (b[o + i * 2 + 1] & 0xFF);
            if (v != 0 && v != 0xFFFF) active = i + 1;
            else if (active > 0) break;
        }
        if (active < 10) return null;
        int[] vals = new int[active];
        for (int i = 0; i < active; i++) vals[i] = ((b[o + i * 2] & 0xFF) << 8) | (b[o + i * 2 + 1] & 0xFF);
        int[] sorted = Arrays.copyOf(vals, active);
        Arrays.sort(sorted);
        int modal = sorted[0], bestCount = 1, cur = sorted[0], curCount = 1;
        for (int i = 1; i < active; i++) {
            if (sorted[i] == cur) {
                if (++curCount > bestCount) { bestCount = curCount; modal = cur; }
            } else { cur = sorted[i]; curCount = 1; }
        }
        return new int[] { active, active - bestCount, modal };
    }

    /** Geely BCD+ASCII 8-byte part number (F1AA/F1AB): 5 BCD bytes (10 digits) + 3 ASCII suffix bytes. */
    static String decodeGeelyPart(byte[] b, int o, int len) {
        if (len < 8) return "";
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            int v = b[o + i] & 0xFF;
            int hi = (v >> 4) & 0xF, lo = v & 0xF;
            if (hi > 9 || lo > 9) return "";
            digits.append(hi).append(lo);
        }
        String suffix = new String(b, o + 5, len - 5, StandardCharsets.US_ASCII).trim();
        return suffix.isEmpty() ? digits.toString() : digits + " " + suffix;
    }

    /** 1D01/4262: 5 x 10-byte records [newMode, oldMode, pad3, globalTime_u32le, pad1]. */
    static String decodeModeLog(byte[] b, int o, int len) {
        if (len < 10 || len % 10 != 0) return "";
        int count = Math.min(5, len / 10);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            int p = o + i * 10;
            int next = b[p] & 0xFF, prev = b[p + 1] & 0xFF;
            long ts = (b[p + 5] & 0xFFL) | ((b[p + 6] & 0xFFL) << 8)
                    | ((b[p + 7] & 0xFFL) << 16) | ((b[p + 8] & 0xFFL) << 24);
            if (ts == 0) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(String.format(Locale.US, "%02X\u2192%02X", prev, next));
        }
        return sb.toString();
    }

    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("ts", timestampMs);
            o.put("responded", respondedCount);
            putD(o, "sohPct", sohPct);
            if (cellVoltagesMv != null) {
                JSONArray a = new JSONArray();
                for (int mv : cellVoltagesMv) a.put(mv);
                o.put("cellsMv", a);
            }
            if (packTempsC != null) {
                JSONArray a = new JSONArray();
                for (double c : packTempsC) a.put(c);
                o.put("tempsC", a);
            }
            if (cellStateSlots > 0) {
                o.put("cellStateSlots", cellStateSlots);
                o.put("cellStateNonDefault", cellStateNonDefault);
                o.put("cellStateModalRaw", cellStateModalRaw);
            }
            putD(o, "cellSocMaxPct", cellSocMaxPct);
            putD(o, "cellSocMinPct", cellSocMinPct);
            putD(o, "cellSocAvgPct", cellSocAvgPct);
            putD(o, "energyLeftWh", energyLeftWh);
            putD(o, "energyRoomWh", energyRoomWh);
            putD(o, "packVoltageV", packVoltageV);
            putD(o, "cellVoltageSumV", cellVoltageSumV);
            putD(o, "chargeLimitKw", chargeLimitKw);
            putD(o, "dischargeLimitKw", dischargeLimitKw);
            putD(o, "estCapacityAh", estCapacityAh);
            putD(o, "estCapacity2Ah", estCapacity2Ah);
            putD(o, "battCoolantInC", battCoolantInC);
            if (warmUpCycles >= 0) o.put("warmUpCycles", warmUpCycles);
            if (becmSwPart != null && !becmSwPart.isEmpty()) o.put("becmSwPart", becmSwPart);
            putD(o, "dcdcLvVoltageV", dcdcLvVoltageV);
            putD(o, "dcdcLvCurrentA", dcdcLvCurrentA);
            putD(o, "dcdcHvPowerW", dcdcHvPowerW);
            putD(o, "dcdcPcbTempC", dcdcPcbTempC);
            putD(o, "obcTempC", obcTempC);
            putD(o, "acInletTemp1C", acInletTemp1C);
            putD(o, "acInletTemp2C", acInletTemp2C);
            putD(o, "acCcResistanceOhm", acCcResistanceOhm);
            putD(o, "obcAvailPowerW", obcAvailPowerW);
            putD(o, "lvQuiescentMa", lvQuiescentMa);
            putD(o, "lvCurrentA", lvCurrentA);
            putD(o, "lvTempC", lvTempC);
            if (lvServiceDays >= 0) o.put("lvServiceDays", lvServiceDays);
            putD(o, "lvCapacityAh", lvCapacityAh);
            putD(o, "lvRelCapacityCn", lvRelCapacityCn);
            putD(o, "lvChargeCycles", lvChargeCycles);
            putD(o, "lvConvDischargeCycles", lvConvDischargeCycles);
            putD(o, "lvDriveDischargeCycles", lvDriveDischargeCycles);
            putD(o, "lvQuiescentCycles", lvQuiescentCycles);
            if (modeTransitionSummary != null && !modeTransitionSummary.isEmpty()) o.put("modeLog", modeTransitionSummary);
            putD(o, "hvCoolantTempHiResC", hvCoolantTempHiResC);
            putD(o, "hvCoolantOutletC", hvCoolantOutletC);
            putD(o, "edriveCoolantC", edriveCoolantC);
            putD(o, "hvCoolingExtC", hvCoolingExtC);
            putD(o, "ambientTempC", ambientTempC);
        } catch (Exception ignored) { }
        return o;
    }

    static DoipSnapshot fromJson(JSONObject o) {
        if (o == null || o.length() == 0) return null;
        Builder b = new Builder(o.optLong("ts", 0L));
        b.respondedCount = o.optInt("responded", 0);
        b.sohPct = optD(o, "sohPct");
        JSONArray cmv = o.optJSONArray("cellsMv");
        if (cmv != null && cmv.length() > 0) {
            b.cellVoltagesMv = new int[cmv.length()];
            for (int i = 0; i < cmv.length(); i++) b.cellVoltagesMv[i] = cmv.optInt(i);
        }
        JSONArray tc = o.optJSONArray("tempsC");
        if (tc != null && tc.length() > 0) {
            b.packTempsC = new double[tc.length()];
            for (int i = 0; i < tc.length(); i++) b.packTempsC[i] = tc.optDouble(i, Double.NaN);
        }
        b.cellStateSlots = o.optInt("cellStateSlots", -1);
        b.cellStateNonDefault = o.optInt("cellStateNonDefault", -1);
        b.cellStateModalRaw = o.optInt("cellStateModalRaw", -1);
        b.cellSocMaxPct = optD(o, "cellSocMaxPct");
        b.cellSocMinPct = optD(o, "cellSocMinPct");
        b.cellSocAvgPct = optD(o, "cellSocAvgPct");
        b.energyLeftWh = optD(o, "energyLeftWh");
        b.energyRoomWh = optD(o, "energyRoomWh");
        b.packVoltageV = optD(o, "packVoltageV");
        b.cellVoltageSumV = optD(o, "cellVoltageSumV");
        b.chargeLimitKw = optD(o, "chargeLimitKw");
        b.dischargeLimitKw = optD(o, "dischargeLimitKw");
        b.estCapacityAh = optD(o, "estCapacityAh");
        b.estCapacity2Ah = optD(o, "estCapacity2Ah");
        b.battCoolantInC = optD(o, "battCoolantInC");
        b.warmUpCycles = o.optInt("warmUpCycles", -1);
        b.becmSwPart = o.optString("becmSwPart", "");
        b.dcdcLvVoltageV = optD(o, "dcdcLvVoltageV");
        b.dcdcLvCurrentA = optD(o, "dcdcLvCurrentA");
        b.dcdcHvPowerW = optD(o, "dcdcHvPowerW");
        b.dcdcPcbTempC = optD(o, "dcdcPcbTempC");
        b.obcTempC = optD(o, "obcTempC");
        b.acInletTemp1C = optD(o, "acInletTemp1C");
        b.acInletTemp2C = optD(o, "acInletTemp2C");
        b.acCcResistanceOhm = optD(o, "acCcResistanceOhm");
        b.obcAvailPowerW = optD(o, "obcAvailPowerW");
        b.lvQuiescentMa = optD(o, "lvQuiescentMa");
        b.lvCurrentA = optD(o, "lvCurrentA");
        b.lvTempC = optD(o, "lvTempC");
        b.lvServiceDays = o.optInt("lvServiceDays", -1);
        b.lvCapacityAh = optD(o, "lvCapacityAh");
        b.lvRelCapacityCn = optD(o, "lvRelCapacityCn");
        b.lvChargeCycles = optD(o, "lvChargeCycles");
        b.lvConvDischargeCycles = optD(o, "lvConvDischargeCycles");
        b.lvDriveDischargeCycles = optD(o, "lvDriveDischargeCycles");
        b.lvQuiescentCycles = optD(o, "lvQuiescentCycles");
        b.modeTransitionSummary = o.optString("modeLog", "");
        b.hvCoolantTempHiResC = optD(o, "hvCoolantTempHiResC");
        b.hvCoolantOutletC = optD(o, "hvCoolantOutletC");
        b.edriveCoolantC = optD(o, "edriveCoolantC");
        b.hvCoolingExtC = optD(o, "hvCoolingExtC");
        b.ambientTempC = optD(o, "ambientTempC");
        DoipSnapshot snap = b.build();
        return snap.hasAny() ? snap : null;
    }

    static DoipSnapshot load(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            return fromJson(new JSONObject(text));
        } catch (Exception ignored) {
            return null;
        }
    }

    void save(File file) {
        if (file == null) return;
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.write(file.toPath(), toJson().toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) { }
    }

    private static void putD(JSONObject o, String key, double v) throws Exception {
        if (Double.isFinite(v)) o.put(key, v);
    }

    private static double optD(JSONObject o, String key) {
        Object v = o.opt(key);
        if (!(v instanceof Number)) return Double.NaN;
        double d = ((Number) v).doubleValue();
        return Double.isFinite(d) ? d : Double.NaN;
    }
}
