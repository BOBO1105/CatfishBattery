package com.catfish.battery;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The BMS's own energy figures, read from the head unit's canspi CAN snapshot (subscribe-only MQTT, 127.0.0.1:1883)
 * through the shared native CAN receiver. History is checked every 60 s parked / 15 s moving.
 * The Galaxy E5's BECM sends them on PropulsionCAN, but the head unit does not map them to APVP or VHAL
 * (both read 0): on the car, 2026-12-01, 0x286 HvBattEgyAvlDcha1 = 26,220 Wh and 0x298 HvBattEgyAvlChrg1 = 16,980 Wh
 * at BMS SOC 60.85 %, so the present window is 43,200 Wh and 26,220 / 43,200 = 60.7 % matches the SOC; 0x293
 * HvBattEgyCdn (SOH) read 95.5 %.
 * Energy left = HvBattEgyAvlDcha1; usable window = HvBattEgyAvlDcha1 + HvBattEgyAvlChrg1 (it already includes ageing,
 * the BMS reserve and temperature). The window is logged once per park to usable.csv (ts,usable_wh,soc) for the
 * Health page.
 */
final class PackEnergy {
    private static final String TAG = "CatfishEnergy";
    // History cadence only; native telemetry expires independently after NativeCanSignals.FRESH_MS.
    static final long POLL_S = 60, MOVING_POLL_S = 15, FRESH_MS = 150_000L;
    /** At most one history row per 6 h: an app restart in the same park must not add a second point. */
    static final long MIN_GAP_MS = 6 * 3_600_000L;
    static final String HEADER = "ts,usable_wh,soc,temp_c";
    /** 13-bit raw x 20 Wh: all ones (8191) is the signal's invalid value. */
    private static final double INVALID_WH = 8191 * 20d;

    static final class Reading {
        final double leftWh, roomWh, sohPct, sohPowerPct;
        final long atMs;

        Reading(double leftWh, double roomWh, double sohPct, long atMs) {
            this(leftWh, roomWh, sohPct, Double.NaN, atMs);
        }

        Reading(double leftWh, double roomWh, double sohPct, double sohPowerPct, long atMs) {
            this.leftWh = leftWh; this.roomWh = roomWh; this.sohPct = sohPct;
            this.sohPowerPct = sohPowerPct; this.atMs = atMs;
        }

        /** HvBattEgyAvlDcha1 + HvBattEgyAvlChrg1. */
        double usableWh() { return leftWh + roomWh; }

        boolean fresh(long now) { return atMs > 0 && now >= atMs && now - atMs <= FRESH_MS; }
    }

    static final class Entry {
        final long ts;
        final double usableWh, soc;
        /** Pack temperature when read (°C), NaN for rows from before 1.9.2: the window shrinks in the cold. */
        final double tempC;

        Entry(long ts, double usableWh, double soc) { this(ts, usableWh, soc, Double.NaN); }

        Entry(long ts, double usableWh, double soc, double tempC) {
            this.ts = ts; this.usableWh = usableWh; this.soc = soc; this.tempC = tempC;
        }
    }

    private static volatile Reading latest;
    private static volatile VehicleProfile.Model nativeModel;
    private static volatile double odometerKm = Double.NaN, odometerHiKm = Double.NaN;
    private static volatile long odometerAt, odometerHiAt;
    private static volatile double nativeSohPowerPct = Double.NaN;
    private static volatile double nativeTotChrgCapAh = Double.NaN, nativeTotDchaCapAh = Double.NaN;
    private static volatile double nativeTotChrgEgyWh = Double.NaN, nativeTotDchaEgyWh = Double.NaN;
    private static volatile long nativeSohPowerAt, nativeTotChrgCapAt, nativeTotDchaCapAt, nativeTotChrgEgyAt, nativeTotDchaEgyAt;

    /** The odometer from CAN 0x160 (1 km steps) while fresh, else NaN. */
    static double odometerKm(long now) {
        if (VehicleProfile.readsCapiHybridTelemetry()) return nativeValue(EvccApiChannel.CAN_ODOMETER);
        return VehicleProfile.usesE245CanLayout() && nativeModel == VehicleProfile.model()
                && nativeFresh(odometerAt, now) ? odometerKm : Double.NaN;
    }

    /** The odometer in 0.1 km (CAN TotDstTrvld 0x103, else BkpOfDstTrvldHiResl 0x3C0) while fresh, else NaN. */
    static double odometerHiResKm(long now) {
        if (VehicleProfile.readsCapiHybridTelemetry()) return nativeValue(EvccApiChannel.CAN_ODOMETER_HIRES);
        return VehicleProfile.usesE245CanLayout() && nativeModel == VehicleProfile.model()
                && nativeFresh(odometerHiAt, now) ? odometerHiKm : Double.NaN;
    }

    private static boolean nativeFresh(long at, long now) {
        return at > 0 && now >= at && now - at <= NativeCanSignals.FRESH_MS;
    }

    private static double nativeValue(int key) {
        Double value = NativeCanFallback.scalar(key, 0, 2_000_000);
        return value == null ? Double.NaN : value;
    }

    /** The 0.1 km odometer in a snapshot: TotDstTrvld, else BkpOfDstTrvldHiResl; NaN when neither frame came. */
    static double hiResOdometer(CanSpiDecoder.Snapshot snapshot) {
        if (snapshot == null || !VehicleProfile.usesE245CanLayout()) return Double.NaN;
        CanSpiDecoder.Signal tot = VehicleProfile.totDistanceInZcu2Frame3F() ? CanSpiDecoder.ODOMETER_TOT_ZCU2_3F : CanSpiDecoder.ODOMETER_TOT;
        for (CanSpiDecoder.Signal s : new CanSpiDecoder.Signal[] { tot, CanSpiDecoder.ODOMETER_HIRES }) {
            double v = s.value(snapshot);
            if (v > 0 && v < 2_000_000) return Math.round(v * 10) / 10d;
        }
        return Double.NaN;
    }

    private final File file;
    private final Supplier<Integer> gear;
    private final Supplier<Double> soc;
    private final List<Entry> entries = new ArrayList<>();
    private ScheduledExecutorService executor;
    private volatile long generation;
    private boolean recordedThisPark;

    PackEnergy(File dir, Supplier<Integer> gear, Supplier<Double> soc) {
        this.file = new File(dir, "usable.csv");
        this.gear = gear;
        this.soc = soc;
        load();
    }

    /** The latest BMS reading: EVCC first (when in EVCC mode and live), else the native canspi CAN reading. */
    static Reading latest() {
        if (!VehicleProfile.usesE245Protocols()) return null;
        if (EvccApiChannel.useEvcc()) {
            Reading ev = EvccApiChannel.bmsEnergyReading(System.currentTimeMillis());
            if (ev != null) return ev;
        }
        return nativeLatest();
    }

    /** Native canspi reading only (ignoring EVCC), for Settings channel diagnostics. */
    static Reading nativeLatest() {
        if (VehicleProfile.readsCapiHybridTelemetry()) return NativeCanFallback.energy(System.currentTimeMillis());
        Reading r = latest;
        return VehicleProfile.usesE245CanLayout() && nativeModel == VehicleProfile.model()
                && r != null && nativeFresh(r.atMs, System.currentTimeMillis()) ? r : null;
    }

    /** Test hook. */
    static void setLatest(Reading r) { latest = r; nativeModel = VehicleProfile.model(); }

    /** Test hook: the canspi 0.1 km odometer as just read. */
    static void setHiResOdometerForTest(double km, long at) {
        odometerHiKm = km; odometerHiAt = at; nativeModel = VehicleProfile.model();
    }

    /** Power fade (HvBattPwrCdn, %) from EVCC CAN or native canspi when available and non-zero, else NaN. */
    static double sohPowerPct(long now) {
        if (!VehicleProfile.usesE245Protocols()) return Double.NaN;
        if (EvccApiChannel.useEvcc()) {
            EvccApiChannel.Reading ev = EvccApiChannel.bmsSohPowerReading();
            if (ev != null) return ev.value;
        }
        if (VehicleProfile.readsCapiHybridTelemetry()) {
            Double v = NativeCanFallback.scalar(EvccApiChannel.CAN_SOH_POWER_PCT, 0.1, 100);
            return v == null ? Double.NaN : v;
        }
        if (VehicleProfile.usesE245CanLayout() && nativeModel == VehicleProfile.model()) {
            if (nativeFresh(nativeSohPowerAt, now) && Double.isFinite(nativeSohPowerPct)) return nativeSohPowerPct;
            Reading r = latest;
            if (r != null && nativeFresh(r.atMs, now) && Double.isFinite(r.sohPowerPct)) return r.sohPowerPct;
        }
        return Double.NaN;
    }

    /** Provenance label for {@link #sohPowerPct(long)}, or empty if unavailable. */
    static String sohPowerSource(long now) {
        if (!VehicleProfile.usesE245Protocols()) return "";
        if (EvccApiChannel.useEvcc()) {
            EvccApiChannel.Reading ev = EvccApiChannel.bmsSohPowerReading();
            if (ev != null) return ev.displaySource();
        }
        if (VehicleProfile.readsCapiHybridTelemetry()) {
            NativeCanSignals.Reading can = NativeCanFallback.reading(EvccApiChannel.CAN_SOH_POWER_PCT, 0.1, 100);
            return can == null ? "" : can.source;
        }
        return Double.isFinite(sohPowerPct(now)) ? "CAN 0x301 HvBattPwrCdn" : "";
    }

    /** Cumulative charged Ah (TotChrgCap, CAN 0x499) from EVCC or native canspi, else NaN. */
    static double totChrgCapAh(long now) {
        if (!VehicleProfile.usesE245Protocols()) return Double.NaN;
        if (EvccApiChannel.useEvcc()) {
            Double ev = EvccApiChannel.bmsTotChrgCapAh();
            if (ev != null) return ev;
        }
        if (VehicleProfile.readsCapiHybridTelemetry()) {
            Double v = NativeCanFallback.scalar(EvccApiChannel.CAN_TOT_CHRG_CAP_AH, 1, 20_000_000);
            return v == null ? Double.NaN : v;
        }
        return VehicleProfile.usesE245CanLayout() && nativeModel == VehicleProfile.model()
                && nativeFresh(nativeTotChrgCapAt, now) ? nativeTotChrgCapAh : Double.NaN;
    }

    /** Cumulative discharged Ah (TotDchaCap, CAN 0x49C) from EVCC or native canspi, else NaN. */
    static double totDchaCapAh(long now) {
        if (!VehicleProfile.usesE245Protocols()) return Double.NaN;
        if (EvccApiChannel.useEvcc()) {
            Double ev = EvccApiChannel.bmsTotDchaCapAh();
            if (ev != null) return ev;
        }
        if (VehicleProfile.readsCapiHybridTelemetry()) {
            Double v = NativeCanFallback.scalar(EvccApiChannel.CAN_TOT_DCHA_CAP_AH, 1, 20_000_000);
            return v == null ? Double.NaN : v;
        }
        return VehicleProfile.usesE245CanLayout() && nativeModel == VehicleProfile.model()
                && nativeFresh(nativeTotDchaCapAt, now) ? nativeTotDchaCapAh : Double.NaN;
    }

    /** Cumulative charged energy (TotChrgEgy, CAN 0x341, Wh) from EVCC or native canspi, else NaN. */
    static double totChrgEgyWh(long now) {
        if (!VehicleProfile.usesE245Protocols()) return Double.NaN;
        if (EvccApiChannel.useEvcc()) {
            Double ev = EvccApiChannel.bmsTotChrgEgyWh();
            if (ev != null) return ev;
        }
        if (VehicleProfile.readsCapiHybridTelemetry()) {
            Double v = NativeCanFallback.scalar(EvccApiChannel.CAN_TOT_CHRG_EGY_WH, 1, 1_000_000_000);
            return v == null ? Double.NaN : v;
        }
        return VehicleProfile.usesE245CanLayout() && nativeModel == VehicleProfile.model()
                && nativeFresh(nativeTotChrgEgyAt, now) ? nativeTotChrgEgyWh : Double.NaN;
    }

    /** Cumulative discharged energy (TotDchaEgy, CAN 0x478, Wh) from EVCC or native canspi, else NaN. */
    static double totDchaEgyWh(long now) {
        if (!VehicleProfile.usesE245Protocols()) return Double.NaN;
        if (EvccApiChannel.useEvcc()) {
            Double ev = EvccApiChannel.bmsTotDchaEgyWh();
            if (ev != null) return ev;
        }
        if (VehicleProfile.readsCapiHybridTelemetry()) {
            Double v = NativeCanFallback.scalar(EvccApiChannel.CAN_TOT_DCHA_EGY_WH, 1, 1_000_000_000);
            return v == null ? Double.NaN : v;
        }
        return VehicleProfile.usesE245CanLayout() && nativeModel == VehicleProfile.model()
                && nativeFresh(nativeTotDchaEgyAt, now) ? nativeTotDchaEgyWh : Double.NaN;
    }

    /** Equivalent full cycles = cumulative discharge Ah (else charge Ah) / rated pack Ah; NaN unless plausible. */
    static double equivCycles(double totDchaAh, double totChrgAh, double capAh) {
        if (!Double.isFinite(capAh) || capAh < 10 || capAh > 500) return Double.NaN;
        double ah = Double.isFinite(totDchaAh) && totDchaAh > 0 ? totDchaAh
                : Double.isFinite(totChrgAh) && totChrgAh > 0 ? totChrgAh : Double.NaN;
        if (!Double.isFinite(ah)) return Double.NaN;
        double cycles = ah / capAh;
        return cycles > 0 && cycles <= 20_000 ? Math.round(cycles * 10d) / 10d : Double.NaN;
    }

    /** The three BMS signals from one snapshot; null unless both energies are present and valid. */
    static Reading decode(CanSpiDecoder.Snapshot snapshot, long now) {
        if (snapshot == null || !VehicleProfile.usesE245CanLayout()
                || snapshot.timestampMs <= 0 || snapshot.timestampMs > now + 1000
                || now - snapshot.timestampMs > NativeCanSignals.FRESH_MS) return null;
        double left = CanSpiDecoder.HV_BATT_EGY_AVL_DCHA.value(snapshot);
        double room = CanSpiDecoder.HV_BATT_EGY_AVL_CHRG.value(snapshot);
        double soh = CanSpiDecoder.HV_BATT_EGY_CDN.value(snapshot);
        double pwr = CanSpiDecoder.HV_BATT_PWR_CDN.value(snapshot);
        if (!valid(left) || !valid(room) || left + room < 1000) return null;
        return new Reading(left, room, soh > 0 && soh <= 100 ? soh : Double.NaN,
                pwr > 0 && pwr <= 100 ? pwr : Double.NaN, Math.min(now, snapshot.timestampMs));
    }

    /** {min, max} of HvBattSocLimMin / Max (0x293), or null when missing or implausible. */
    static double[] socWindow(CanSpiDecoder.Snapshot snapshot) {
        if (VehicleProfile.readsCapiHybridTelemetry()) {
            Double min = NativeCanFallback.scalar(EvccApiChannel.CAN_SOC_MIN, 0, 20);
            Double max = NativeCanFallback.scalar(EvccApiChannel.CAN_SOC_MAX, 80, 100);
            return min != null && max != null && max > min ? new double[]{min, max} : null;
        }
        if (snapshot == null || !VehicleProfile.usesE245CanLayout()) return null;
        double min = CanSpiDecoder.HV_BATT_SOC_LIM_MIN.value(snapshot), max = CanSpiDecoder.HV_BATT_SOC_LIM_MAX.value(snapshot);
        return min >= 0 && min <= 20 && max >= 80 && max <= 100 ? new double[]{min, max} : null;
    }

    private static boolean valid(double wh) { return Double.isFinite(wh) && wh >= 0 && wh < INVALID_WH; }

    /** Called only by the current native receiver after timestamp/replay validation. */
    static synchronized void acceptNative(CanSpiDecoder.Snapshot snapshot, long now) {
        if (!VehicleProfile.usesE245CanLayout()) return;
        nativeModel = VehicleProfile.model();
        latest = decode(snapshot, now);
        double odo = snapshot == null ? Double.NaN : CanSpiDecoder.ODOMETER.value(snapshot);
        odometerKm = odo > 0 && odo < 2_000_000 ? odo : Double.NaN;
        odometerHiKm = hiResOdometer(snapshot);
        long at = snapshot == null ? 0 : Math.min(now, snapshot.timestampMs);
        odometerAt = Double.isFinite(odometerKm) ? at : 0;
        odometerHiAt = Double.isFinite(odometerHiKm) ? at : 0;
        double pwr = snapshot == null ? Double.NaN : CanSpiDecoder.HV_BATT_PWR_CDN.value(snapshot);
        nativeSohPowerPct = pwr > 0 && pwr <= 100 ? pwr : Double.NaN;
        nativeSohPowerAt = Double.isFinite(nativeSohPowerPct) ? at : 0;
        double chrgCap = snapshot == null ? Double.NaN : CanSpiDecoder.TOT_CHRG_CAP.value(snapshot);
        nativeTotChrgCapAh = chrgCap >= 1 && chrgCap <= 20_000_000 ? Math.round(chrgCap * 100d) / 100d : Double.NaN;
        nativeTotChrgCapAt = Double.isFinite(nativeTotChrgCapAh) ? at : 0;
        double dchaCap = snapshot == null ? Double.NaN : CanSpiDecoder.TOT_DCHA_CAP.value(snapshot);
        nativeTotDchaCapAh = dchaCap >= 1 && dchaCap <= 20_000_000 ? Math.round(dchaCap * 100d) / 100d : Double.NaN;
        nativeTotDchaCapAt = Double.isFinite(nativeTotDchaCapAh) ? at : 0;
        double chrgEgy = snapshot == null ? Double.NaN : CanSpiDecoder.TOT_CHRG_EGY.value(snapshot);
        nativeTotChrgEgyWh = chrgEgy >= 1 && chrgEgy <= 1_000_000_000 ? chrgEgy : Double.NaN;
        nativeTotChrgEgyAt = Double.isFinite(nativeTotChrgEgyWh) ? at : 0;
        double dchaEgy = snapshot == null ? Double.NaN : CanSpiDecoder.TOT_DCHA_EGY.value(snapshot);
        nativeTotDchaEgyWh = dchaEgy >= 1 && dchaEgy <= 1_000_000_000 ? dchaEgy : Double.NaN;
        nativeTotDchaEgyAt = Double.isFinite(nativeTotDchaEgyWh) ? at : 0;
    }

    static synchronized void clearNative() {
        latest = null;
        nativeModel = null;
        odometerKm = odometerHiKm = Double.NaN;
        odometerAt = odometerHiAt = 0;
        nativeSohPowerPct = nativeTotChrgCapAh = nativeTotDchaCapAh = nativeTotChrgEgyWh = nativeTotDchaEgyWh = Double.NaN;
        nativeSohPowerAt = nativeTotChrgCapAt = nativeTotDchaCapAt = nativeTotChrgEgyAt = nativeTotDchaEgyAt = 0;
    }

    synchronized void start() {
        if (executor != null || !VehicleProfile.usesE245Protocols()) return;
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "CFPackEnergy"); t.setDaemon(true); return t;
        });
        long poll = generation;
        executor.schedule(() -> run(poll), 2, TimeUnit.SECONDS);
    }

    private void run(long poll) {
        try { tick(System.currentTimeMillis(), poll); }
        catch (RuntimeException e) { Log.w(TAG, "BMS energy poll failed", e); }
        synchronized (this) {
            if (executor == null || poll != generation) return;
            boolean moving = CarSignals.value(CarSignals.Q.SPEED) > 2;
            executor.schedule(() -> run(poll), moving ? MOVING_POLL_S : POLL_S, TimeUnit.SECONDS);
        }
    }

    synchronized void stop() {
        if (executor != null) executor.shutdownNow();
        executor = null;
        generation++;
    }

    void tick(long now) { tick(now, generation); }

    private void tick(long now, long poll) {
        if (poll != generation || !VehicleProfile.usesE245Protocols()) return;
        Reading evcc = EvccApiChannel.useEvcc() ? EvccApiChannel.bmsEnergyReading(now) : null;
        accept(now, poll, evcc);
    }

    private synchronized void accept(long now, long poll, Reading evcc) {
        if (poll != generation || !VehicleProfile.usesE245Protocols()) return;
        Double min = NativeCanFallback.scalar(EvccApiChannel.CAN_SOC_MIN, 0, 20);
        Double max = NativeCanFallback.scalar(EvccApiChannel.CAN_SOC_MAX, 80, 100);
        if (min != null && max != null && max > min) VehicleProfile.observeSocWindow(min, max);
        Reading r = nativeLatest();
        Reading active = evcc != null ? evcc : r;
        if (active == null) return;
        VehicleProfile.observeUsableEnergy(active.usableWh());
        Integer g = gear.get();
        if (g == null || g != SohRecorder.GEAR_PARK) { recordedThisPark = false; return; }
        if (recordedThisPark) return;
        recordedThisPark = true;
        if (!shouldRecord(entries.isEmpty() ? null : entries.get(entries.size() - 1), now)) return;
        Double s = soc.get();
        Double temperature = NativeCanFallback.scalar(VehicleBatteryReader.HV_TEMP_AVG_C, -40, 80);
        double t = temperature == null ? Double.NaN : temperature;
        append(new Entry(now, active.usableWh(), s == null ? Double.NaN : s, t > -40 && t < 80 ? t : Double.NaN));
    }

    static boolean shouldRecord(Entry last, long now) { return last == null || now - last.ts >= MIN_GAP_MS; }

    /** Records a live TCAM BMS usable window (HvBattEgyAvlDcha1 + Chrg1) into usable.csv on the isolated TCAM history. */
    synchronized boolean recordTcam(long now, double usableWh, double socPct, double tempC) {
        if (!Double.isFinite(usableWh) || usableWh < 5000 || usableWh > 300_000) return false;
        VehicleProfile.observeUsableEnergy(usableWh);
        Entry last = entries.isEmpty() ? null : entries.get(entries.size() - 1);
        if (!shouldRecord(last, now)) return false;
        double s = Double.isFinite(socPct) && socPct >= 0 && socPct <= 100 ? socPct : Double.NaN;
        double t = Double.isFinite(tempC) && tempC > -40 && tempC < 80 ? tempC : Double.NaN;
        append(new Entry(now, usableWh, s, t));
        return true;
    }

    private void append(Entry e) {
        entries.add(e);
        try {
            if (!file.exists()) {
                File parent = file.getParentFile();
                if (parent != null) parent.mkdirs();
                Files.write(file.toPath(), (HEADER + "\n").getBytes(StandardCharsets.UTF_8));
            }
            Files.write(file.toPath(), (row(e) + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        } catch (IOException ex) {
            Log.w(TAG, "Usable energy history not saved", ex);
        }
    }

    static String row(Entry e) {
        return String.format(Locale.ROOT, "%d,%.0f,%s,%s", e.ts, e.usableWh, Double.isNaN(e.soc) ? "" : String.format(Locale.ROOT, "%.1f", e.soc),
                Double.isNaN(e.tempC) ? "" : String.format(Locale.ROOT, "%.1f", e.tempC));
    }

    static Entry parse(String line) {
        String[] parts = line.split(",", -1);
        if (parts.length < 2) return null;
        try {
            double soc = parts.length > 2 && !parts[2].trim().isEmpty() ? Double.parseDouble(parts[2].trim()) : Double.NaN;
            double temp = parts.length > 3 && !parts[3].trim().isEmpty() ? Double.parseDouble(parts[3].trim()) : Double.NaN;
            return new Entry(Long.parseLong(parts[0].trim()), Double.parseDouble(parts[1].trim()), soc, temp);
        } catch (NumberFormatException header) {
            return null;
        }
    }

    private void load() {
        if (!file.exists()) return;
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                Entry e = parse(line);
                if (e != null) entries.add(e);
            }
        } catch (IOException e) {
            Log.w(TAG, "Usable energy history unreadable", e);
        }
    }

    synchronized List<Entry> entries() { return Collections.unmodifiableList(new ArrayList<>(entries)); }
}
