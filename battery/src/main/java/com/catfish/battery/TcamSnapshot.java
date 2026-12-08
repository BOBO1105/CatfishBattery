package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;

/**
 * Pure-JVM decoded snapshot of read-only TCAM tmpfs (/tmp/*_up) telemetry.
 * All numeric fields default to NaN / -1 when absent so unsupported fields never overwrite valid native values.
 */
final class TcamSnapshot {
    /** Live freshness window (ms) for fusing TCAM readings into UI and logger calculations. */
    static final long LIVE_MAX_AGE_MS = 30_000L;
    /** Carry-over window (ms) for transient event files (such as hvbattVoltage_event_up on Lynk & Co Z20). */
    static final long TRANSIENT_CELL_CARRY_MS = 90_000L;

    final long timestampMs;
    final long cellsAtMs;
    final long tempsAtMs;
    final int fieldCount;

    // HV pack live telemetry
    final double bmsSocPct;         // AIC_1s hvBattSoc (0.05 %)
    final double packVoltageV;      // hvbattVoltage battU (0.1 V) or AIC_1s hvBattUDc (0.25 V)
    final double packCurrentA;      // hvbattVoltage hvBattIDc1 (raw * 0.1 - 1638.0 A)
    final int[] cellVoltagesMv;     // hvbattVoltage hvBattCellUInfo (1..N cells in mV)
    final int cellMaxNo;            // 1-based max cell index, -1 if absent
    final int cellMinNo;            // 1-based min cell index, -1 if absent
    final double[] packTempsC;      // hvbattTemp hvBattCellTInfo (raw - 40 °C)
    final double hvTempMaxC;        // newenergy_1s hvBattT[0] (0.1 °C) or max(packTempsC)
    final double hvTempAvgC;        // newenergy_1s hvBattT[1] (0.1 °C) or avg(packTempsC)
    final double hvTempMinC;        // newenergy_1s hvBattT[2] (0.1 °C) or min(packTempsC)
    final String batteryCode;       // hvbattCode GB/T 34014 traceability code (24 chars)

    // HV loads & converter (newenergy_1s / AIC_1s)
    final double dcdcPowerW;        // newenergy_1s hvConvPwrAct (20 W)
    final double hvAuxPowerW;       // newenergy_1s hvAuxActPwr (20 W)
    final double cabinThermW;       // newenergy_1s acEgyDistbn (20 W)
    final double battThermW;        // newenergy_1s thmEgyDistbn (20 W)
    final double dcBusVoltageV;     // newenergy_1s uDcDcActHiSide (0.125 V)

    // 12 V battery IBS & odometer (VMM_1s / VMM_15s)
    final double lvVoltageV;        // VMM_1s vehBattU (0.1 V) or newenergy_1s cPSRU (0.1 V)
    final double lvSocPct;          // VMM_1s battSocRaw (0.1 %)
    final double lvCurrentA;        // VMM_1s battIRaw (raw / 64 - 512 A)
    final double lvTempC;           // VMM_1s battTRaw (raw * 0.5 - 128 °C)
    final double lvResistanceMohm;  // VMM_1s battRRaw (0.1 mOhm)
    final int lvServiceDays;        // VMM_15s battTiInSrvRaw (days), -1 if absent
    final double lvCapacityAh;      // VMM_15s battCpEstimdRaw (Ah)
    final double lvRelCapacityCn;   // VMM_15s battCpRel (0.01 Cn)
    final double odometerKm;        // VMM_15s totDstTrvld (0.1 km) or VMM_1s bkpOfDstTrvld (1 km)

    // 15 s deep battery telemetry (newenergy_15s / AIC_15s, carried across 5 s polls)
    final double energyLeftWh;      // newenergy_15s hvBattEgyAvlDcha1 (20 Wh)
    final double energyRoomWh;      // newenergy_15s hvBattEgyAvlChrg1 (20 Wh)
    final double hvBattCapAh;       // newenergy_15s hvBattCap (0.1 Ah)
    final double totChrgCapAh;      // newenergy_15s totChrgCap (0.01 Ah)
    final double totDchaCapAh;      // newenergy_15s totDchaCap (0.01 Ah)
    final double totChrgEgyWh;      // newenergy_15s totChrgEgy (Wh)
    final double totDchaEgyWh;      // newenergy_15s totDchaEgy (Wh)
    final double sohPct;            // AIC_15s hvBattEgyCdn (0.5 %)
    final double sohPowerPct;       // AIC_15s hvBattPwrCdn (0.5 %)
    final double hvCoolantInC;      // AIC_15s hvBattCooltT (raw * 0.1 - 60 °C)
    final double hvCoolantOutC;     // AIC_15s hvBattCooltOutletT (raw * 0.1 - 60 °C)
    final double hvIsoRKohm;        // newenergy_15s hvIsoR
    final int hvBattBalFlg;         // newenergy_15s hvBattBalFlg (-1 unknown, 0 off, >0 active)
    final double socLimMinPct;      // newenergy_15s hvBattSocLimMin (0.05 %)
    final double socLimMaxPct;      // newenergy_15s hvBattSocLimMax (0.05 %)

    private TcamSnapshot(Builder b) {
        timestampMs = b.timestampMs;
        cellsAtMs = b.cellsAtMs > 0 ? b.cellsAtMs : (b.cellVoltagesMv != null && b.cellVoltagesMv.length > 0 ? b.timestampMs : 0L);
        tempsAtMs = b.tempsAtMs > 0 ? b.tempsAtMs : (b.packTempsC != null && b.packTempsC.length > 0 ? b.timestampMs : 0L);
        fieldCount = b.fieldCount;
        bmsSocPct = b.bmsSocPct;
        packVoltageV = b.packVoltageV;
        packCurrentA = b.packCurrentA;
        cellVoltagesMv = b.cellVoltagesMv == null ? null : Arrays.copyOf(b.cellVoltagesMv, b.cellVoltagesMv.length);
        cellMaxNo = b.cellMaxNo;
        cellMinNo = b.cellMinNo;
        packTempsC = b.packTempsC == null ? null : Arrays.copyOf(b.packTempsC, b.packTempsC.length);
        hvTempMaxC = b.hvTempMaxC;
        hvTempAvgC = b.hvTempAvgC;
        hvTempMinC = b.hvTempMinC;
        batteryCode = b.batteryCode == null ? "" : b.batteryCode;
        dcdcPowerW = b.dcdcPowerW;
        hvAuxPowerW = b.hvAuxPowerW;
        cabinThermW = b.cabinThermW;
        battThermW = b.battThermW;
        dcBusVoltageV = b.dcBusVoltageV;
        lvVoltageV = b.lvVoltageV;
        lvSocPct = b.lvSocPct;
        lvCurrentA = b.lvCurrentA;
        lvTempC = b.lvTempC;
        lvResistanceMohm = b.lvResistanceMohm;
        lvServiceDays = b.lvServiceDays;
        lvCapacityAh = b.lvCapacityAh;
        lvRelCapacityCn = b.lvRelCapacityCn;
        odometerKm = b.odometerKm;
        energyLeftWh = b.energyLeftWh;
        energyRoomWh = b.energyRoomWh;
        hvBattCapAh = b.hvBattCapAh;
        totChrgCapAh = b.totChrgCapAh;
        totDchaCapAh = b.totDchaCapAh;
        totChrgEgyWh = b.totChrgEgyWh;
        totDchaEgyWh = b.totDchaEgyWh;
        sohPct = b.sohPct;
        sohPowerPct = b.sohPowerPct;
        hvCoolantInC = b.hvCoolantInC;
        hvCoolantOutC = b.hvCoolantOutC;
        hvIsoRKohm = b.hvIsoRKohm;
        hvBattBalFlg = b.hvBattBalFlg;
        socLimMinPct = b.socLimMinPct;
        socLimMaxPct = b.socLimMaxPct;
    }

    boolean hasAny() {
        return fieldCount > 0 || (cellVoltagesMv != null && cellVoltagesMv.length > 0)
                || Double.isFinite(packVoltageV) || Double.isFinite(bmsSocPct) || Double.isFinite(lvVoltageV);
    }

    /** Equivalent full cycles from cumulative throughput Ah / rated Ah; NaN when unavailable. */
    double equivCycles() {
        return PackEnergy.equivCycles(totDchaCapAh, totChrgCapAh, hvBattCapAh);
    }

    /** True when at least one TCAM checkup/diagnostic metric is available for the Health summary card. */
    boolean hasCheckupMetrics() {
        return Double.isFinite(sohPowerPct)
                || Double.isFinite(equivCycles())
                || Double.isFinite(hvIsoRKohm)
                || hvBattBalFlg >= 0
                || Double.isFinite(hvCoolantInC)
                || Double.isFinite(hvCoolantOutC)
                || Double.isFinite(lvResistanceMohm)
                || lvServiceDays >= 0
                || Double.isFinite(lvCapacityAh)
                || Double.isFinite(lvRelCapacityCn)
                || !batteryCode.isEmpty();
    }

    boolean isFresh(long nowMs) {
        return timestampMs > 0 && nowMs >= timestampMs && (nowMs - timestampMs) <= LIVE_MAX_AGE_MS;
    }

    int cellCount() { return cellVoltagesMv == null ? 0 : cellVoltagesMv.length; }

    int tempSensorCount() { return packTempsC == null ? 0 : packTempsC.length; }

    double cellMaxV() {
        if (cellVoltagesMv == null || cellVoltagesMv.length == 0) return Double.NaN;
        int max = Integer.MIN_VALUE;
        for (int mv : cellVoltagesMv) if (mv > max) max = mv;
        return max / 1000d;
    }

    double cellMinV() {
        if (cellVoltagesMv == null || cellVoltagesMv.length == 0) return Double.NaN;
        int min = Integer.MAX_VALUE;
        for (int mv : cellVoltagesMv) if (mv < min) min = mv;
        return min / 1000d;
    }

    double cellDiffMv() {
        if (cellVoltagesMv == null || cellVoltagesMv.length < 2) return Double.NaN;
        CellChemistry chem = CellChemistry.analyze(cellVoltagesMv, VehicleProfile.mixedNmcMask(cellVoltagesMv.length));
        if (chem.mixed) {
            Integer eff = chem.effectiveSpreadMv();
            return eff == null ? Double.NaN : eff.doubleValue();
        }
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int mv : cellVoltagesMv) {
            if (mv < min) min = mv;
            if (mv > max) max = mv;
        }
        return max >= min ? (double) (max - min) : Double.NaN;
    }

    /** Carries slow 15 s / static fields and recent transient cell/temp event frames across 5 s polls. */
    TcamSnapshot mergeSlowFrom(TcamSnapshot prev) {
        if (prev == null) return this;
        Builder b = toBuilder(Math.max(timestampMs, prev.timestampMs));
        boolean prevNewer = prev.timestampMs > timestampMs;
        if (prev.cellVoltagesMv != null && prev.cellVoltagesMv.length > 0
                && prev.cellsAtMs > 0
                && Math.abs(b.timestampMs - prev.cellsAtMs) <= TRANSIENT_CELL_CARRY_MS
                && (b.cellVoltagesMv == null || b.cellVoltagesMv.length == 0 || prev.cellsAtMs > b.cellsAtMs)) {
            b.cellVoltagesMv = Arrays.copyOf(prev.cellVoltagesMv, prev.cellVoltagesMv.length);
            b.cellsAtMs = prev.cellsAtMs;
            if (prev.cellMaxNo > 0) b.cellMaxNo = prev.cellMaxNo;
            if (prev.cellMinNo > 0) b.cellMinNo = prev.cellMinNo;
        }
        if (prev.packTempsC != null && prev.packTempsC.length > 0
                && prev.tempsAtMs > 0
                && Math.abs(b.timestampMs - prev.tempsAtMs) <= TRANSIENT_CELL_CARRY_MS
                && (b.packTempsC == null || b.packTempsC.length == 0 || prev.tempsAtMs > b.tempsAtMs)) {
            b.packTempsC = Arrays.copyOf(prev.packTempsC, prev.packTempsC.length);
            b.tempsAtMs = prev.tempsAtMs;
        }
        if (b.batteryCode.isEmpty() && !prev.batteryCode.isEmpty()) b.batteryCode = prev.batteryCode;
        if ((b.lvServiceDays < 0 || prevNewer) && prev.lvServiceDays >= 0) b.lvServiceDays = prev.lvServiceDays;
        if ((!Double.isFinite(b.lvCapacityAh) || prevNewer) && Double.isFinite(prev.lvCapacityAh)) b.lvCapacityAh = prev.lvCapacityAh;
        if ((!Double.isFinite(b.lvRelCapacityCn) || prevNewer) && Double.isFinite(prev.lvRelCapacityCn)) b.lvRelCapacityCn = prev.lvRelCapacityCn;
        if ((!Double.isFinite(b.energyLeftWh) || prevNewer) && Double.isFinite(prev.energyLeftWh)) b.energyLeftWh = prev.energyLeftWh;
        if ((!Double.isFinite(b.energyRoomWh) || prevNewer) && Double.isFinite(prev.energyRoomWh)) b.energyRoomWh = prev.energyRoomWh;
        if ((!Double.isFinite(b.hvBattCapAh) || prevNewer) && Double.isFinite(prev.hvBattCapAh)) b.hvBattCapAh = prev.hvBattCapAh;
        if ((!Double.isFinite(b.totChrgCapAh) || prevNewer) && Double.isFinite(prev.totChrgCapAh)) b.totChrgCapAh = prev.totChrgCapAh;
        if ((!Double.isFinite(b.totDchaCapAh) || prevNewer) && Double.isFinite(prev.totDchaCapAh)) b.totDchaCapAh = prev.totDchaCapAh;
        if ((!Double.isFinite(b.totChrgEgyWh) || prevNewer) && Double.isFinite(prev.totChrgEgyWh)) b.totChrgEgyWh = prev.totChrgEgyWh;
        if ((!Double.isFinite(b.totDchaEgyWh) || prevNewer) && Double.isFinite(prev.totDchaEgyWh)) b.totDchaEgyWh = prev.totDchaEgyWh;
        if ((!Double.isFinite(b.sohPct) || prevNewer) && Double.isFinite(prev.sohPct)) b.sohPct = prev.sohPct;
        if ((!Double.isFinite(b.sohPowerPct) || prevNewer) && Double.isFinite(prev.sohPowerPct)) b.sohPowerPct = prev.sohPowerPct;
        if ((!Double.isFinite(b.hvCoolantInC) || prevNewer) && Double.isFinite(prev.hvCoolantInC)) b.hvCoolantInC = prev.hvCoolantInC;
        if ((!Double.isFinite(b.hvCoolantOutC) || prevNewer) && Double.isFinite(prev.hvCoolantOutC)) b.hvCoolantOutC = prev.hvCoolantOutC;
        if ((!Double.isFinite(b.hvIsoRKohm) || prevNewer) && Double.isFinite(prev.hvIsoRKohm)) b.hvIsoRKohm = prev.hvIsoRKohm;
        if ((b.hvBattBalFlg < 0 || prevNewer) && prev.hvBattBalFlg >= 0) b.hvBattBalFlg = prev.hvBattBalFlg;
        if ((!Double.isFinite(b.socLimMinPct) || prevNewer) && Double.isFinite(prev.socLimMinPct)) b.socLimMinPct = prev.socLimMinPct;
        if ((!Double.isFinite(b.socLimMaxPct) || prevNewer) && Double.isFinite(prev.socLimMaxPct)) b.socLimMaxPct = prev.socLimMaxPct;
        b.recount();
        return b.build();
    }

    Builder toBuilder(long newTsMs) {
        Builder b = new Builder(newTsMs);
        b.cellsAtMs = cellsAtMs;
        b.tempsAtMs = tempsAtMs;
        b.bmsSocPct = bmsSocPct;
        b.packVoltageV = packVoltageV;
        b.packCurrentA = packCurrentA;
        b.cellVoltagesMv = cellVoltagesMv == null ? null : Arrays.copyOf(cellVoltagesMv, cellVoltagesMv.length);
        b.cellMaxNo = cellMaxNo;
        b.cellMinNo = cellMinNo;
        b.packTempsC = packTempsC == null ? null : Arrays.copyOf(packTempsC, packTempsC.length);
        b.hvTempMaxC = hvTempMaxC;
        b.hvTempAvgC = hvTempAvgC;
        b.hvTempMinC = hvTempMinC;
        b.batteryCode = batteryCode;
        b.dcdcPowerW = dcdcPowerW;
        b.hvAuxPowerW = hvAuxPowerW;
        b.cabinThermW = cabinThermW;
        b.battThermW = battThermW;
        b.dcBusVoltageV = dcBusVoltageV;
        b.lvVoltageV = lvVoltageV;
        b.lvSocPct = lvSocPct;
        b.lvCurrentA = lvCurrentA;
        b.lvTempC = lvTempC;
        b.lvResistanceMohm = lvResistanceMohm;
        b.lvServiceDays = lvServiceDays;
        b.lvCapacityAh = lvCapacityAh;
        b.lvRelCapacityCn = lvRelCapacityCn;
        b.odometerKm = odometerKm;
        b.energyLeftWh = energyLeftWh;
        b.energyRoomWh = energyRoomWh;
        b.hvBattCapAh = hvBattCapAh;
        b.totChrgCapAh = totChrgCapAh;
        b.totDchaCapAh = totDchaCapAh;
        b.totChrgEgyWh = totChrgEgyWh;
        b.totDchaEgyWh = totDchaEgyWh;
        b.sohPct = sohPct;
        b.sohPowerPct = sohPowerPct;
        b.hvCoolantInC = hvCoolantInC;
        b.hvCoolantOutC = hvCoolantOutC;
        b.hvIsoRKohm = hvIsoRKohm;
        b.hvBattBalFlg = hvBattBalFlg;
        b.socLimMinPct = socLimMinPct;
        b.socLimMaxPct = socLimMaxPct;
        b.fieldCount = fieldCount;
        return b;
    }

    JSONObject toJson(long nowMs) {
        JSONObject o = new JSONObject();
        try {
            o.put("ts", timestampMs);
            o.put("ageMs", timestampMs > 0 && nowMs >= timestampMs ? nowMs - timestampMs : 0L);
            o.put("fields", fieldCount);
            putD(o, "bmsSocPct", bmsSocPct);
            putD(o, "packVoltageV", packVoltageV);
            putD(o, "packCurrentA", packCurrentA);
            if (cellVoltagesMv != null) {
                o.put("cellCount", cellVoltagesMv.length);
                JSONArray a = new JSONArray();
                for (int mv : cellVoltagesMv) a.put(mv);
                o.put("cellsMv", a);
            }
            if (cellMaxNo > 0) o.put("cellMaxNo", cellMaxNo);
            if (cellMinNo > 0) o.put("cellMinNo", cellMinNo);
            if (packTempsC != null) {
                o.put("tempCount", packTempsC.length);
                JSONArray a = new JSONArray();
                for (double c : packTempsC) a.put(c);
                o.put("tempsC", a);
            }
            putD(o, "hvTempMaxC", hvTempMaxC);
            putD(o, "hvTempAvgC", hvTempAvgC);
            putD(o, "hvTempMinC", hvTempMinC);
            if (!batteryCode.isEmpty()) o.put("batteryCode", batteryCode);
            putD(o, "dcdcPowerW", dcdcPowerW);
            putD(o, "hvAuxPowerW", hvAuxPowerW);
            putD(o, "cabinThermW", cabinThermW);
            putD(o, "battThermW", battThermW);
            putD(o, "dcBusVoltageV", dcBusVoltageV);
            putD(o, "lvVoltageV", lvVoltageV);
            putD(o, "lvSocPct", lvSocPct);
            putD(o, "lvCurrentA", lvCurrentA);
            putD(o, "lvTempC", lvTempC);
            putD(o, "lvResistanceMohm", lvResistanceMohm);
            if (lvServiceDays >= 0) o.put("lvServiceDays", lvServiceDays);
            putD(o, "lvCapacityAh", lvCapacityAh);
            putD(o, "lvRelCapacityCn", lvRelCapacityCn);
            putD(o, "odometerKm", odometerKm);
            putD(o, "energyLeftWh", energyLeftWh);
            putD(o, "energyRoomWh", energyRoomWh);
            putD(o, "hvBattCapAh", hvBattCapAh);
            putD(o, "totChrgCapAh", totChrgCapAh);
            putD(o, "totDchaCapAh", totDchaCapAh);
            putD(o, "totChrgEgyWh", totChrgEgyWh);
            putD(o, "totDchaEgyWh", totDchaEgyWh);
            putD(o, "equivCycles", equivCycles());
            putD(o, "sohPct", sohPct);
            putD(o, "sohPowerPct", sohPowerPct);
            putD(o, "hvCoolantInC", hvCoolantInC);
            putD(o, "hvCoolantOutC", hvCoolantOutC);
            putD(o, "hvIsoRKohm", hvIsoRKohm);
            if (hvBattBalFlg >= 0) o.put("hvBattBalFlg", hvBattBalFlg);
            putD(o, "socLimMinPct", socLimMinPct);
            putD(o, "socLimMaxPct", socLimMaxPct);
        } catch (Exception ignored) { }
        return o;
    }

    private static void putD(JSONObject o, String key, double v) throws Exception {
        if (Double.isFinite(v)) o.put(key, v);
    }

    static final class Builder {
        final long timestampMs;
        long cellsAtMs, tempsAtMs;
        int fieldCount;
        double bmsSocPct = Double.NaN;
        double packVoltageV = Double.NaN;
        double packCurrentA = Double.NaN;
        int[] cellVoltagesMv;
        int cellMaxNo = -1, cellMinNo = -1;
        double[] packTempsC;
        double hvTempMaxC = Double.NaN, hvTempAvgC = Double.NaN, hvTempMinC = Double.NaN;
        String batteryCode = "";
        double dcdcPowerW = Double.NaN, hvAuxPowerW = Double.NaN, cabinThermW = Double.NaN, battThermW = Double.NaN;
        double dcBusVoltageV = Double.NaN;
        double lvVoltageV = Double.NaN, lvSocPct = Double.NaN, lvCurrentA = Double.NaN, lvTempC = Double.NaN;
        double lvResistanceMohm = Double.NaN;
        int lvServiceDays = -1;
        double lvCapacityAh = Double.NaN, lvRelCapacityCn = Double.NaN, odometerKm = Double.NaN;
        double energyLeftWh = Double.NaN, energyRoomWh = Double.NaN, hvBattCapAh = Double.NaN, sohPct = Double.NaN;
        double totChrgCapAh = Double.NaN, totDchaCapAh = Double.NaN, totChrgEgyWh = Double.NaN, totDchaEgyWh = Double.NaN;
        double sohPowerPct = Double.NaN;
        double hvCoolantInC = Double.NaN, hvCoolantOutC = Double.NaN;
        double hvIsoRKohm = Double.NaN;
        int hvBattBalFlg = -1;
        double socLimMinPct = Double.NaN, socLimMaxPct = Double.NaN;

        Builder(long timestampMs) { this.timestampMs = timestampMs; }

        void recount() {
            int n = 0;
            if (Double.isFinite(bmsSocPct)) n++;
            if (Double.isFinite(packVoltageV)) n++;
            if (Double.isFinite(packCurrentA)) n++;
            if (cellVoltagesMv != null && cellVoltagesMv.length > 0) n++;
            if (packTempsC != null && packTempsC.length > 0) n++;
            if (Double.isFinite(hvTempAvgC)) n++;
            if (batteryCode != null && !batteryCode.isEmpty()) n++;
            if (Double.isFinite(dcdcPowerW)) n++;
            if (Double.isFinite(hvAuxPowerW)) n++;
            if (Double.isFinite(cabinThermW)) n++;
            if (Double.isFinite(battThermW)) n++;
            if (Double.isFinite(dcBusVoltageV)) n++;
            if (Double.isFinite(lvVoltageV)) n++;
            if (Double.isFinite(lvSocPct)) n++;
            if (Double.isFinite(lvCurrentA)) n++;
            if (Double.isFinite(lvTempC)) n++;
            if (Double.isFinite(lvResistanceMohm)) n++;
            if (lvServiceDays >= 0) n++;
            if (Double.isFinite(lvCapacityAh)) n++;
            if (Double.isFinite(lvRelCapacityCn)) n++;
            if (Double.isFinite(odometerKm)) n++;
            if (Double.isFinite(energyLeftWh)) n++;
            if (Double.isFinite(energyRoomWh)) n++;
            if (Double.isFinite(hvBattCapAh)) n++;
            if (Double.isFinite(totChrgCapAh)) n++;
            if (Double.isFinite(totDchaCapAh)) n++;
            if (Double.isFinite(totChrgEgyWh)) n++;
            if (Double.isFinite(totDchaEgyWh)) n++;
            if (Double.isFinite(sohPct)) n++;
            if (Double.isFinite(sohPowerPct)) n++;
            if (Double.isFinite(hvCoolantInC)) n++;
            if (Double.isFinite(hvCoolantOutC)) n++;
            if (Double.isFinite(hvIsoRKohm)) n++;
            if (hvBattBalFlg >= 0) n++;
            fieldCount = n;
        }

        TcamSnapshot build() {
            recount();
            return new TcamSnapshot(this);
        }
    }
}
