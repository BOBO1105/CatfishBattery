package com.catfish.battery;

import android.content.Context;

import java.io.File;

/**
 * One battery reader + logger shared by every consumer (the web console and the in-app Battery
 * category), so the APVP subscription, the CSV logger exist once no matter
 * how many views show the data. Reference counted: the first acquire starts them, the last release
 * stops them.
 */
final class BatteryDataHub {
    private static final String PREF_UI = "battery_ui";
    private static final String PREF_DOIP_ENABLED = "doip_enabled";

    private static volatile VehicleBatteryReader reader;
    private static BatteryLogger logger;
    private static SohRecorder soh;
    private static PackEnergy energy;
    private static EnergyLedger ledger;
    private static volatile DoipSnapshot latestDoip;
    private static volatile boolean doipEnabled = true;
    private static volatile boolean doipProtocolMismatch;
    private static volatile boolean activeTcamStorage;
    private static File doipFile;
    private static int users;
    private static Context appContext;

    private static final String[] PRE_TCAM_HISTORY_FILES = {
            "battery-log.csv", "battery-log.1.csv",
            "charge-sessions.csv", "charge-sessions.1.csv", "charge-open.csv",
            "charge-entries.csv", "charge-chargers.csv",
            "energy-totals.csv",
            "trips.csv", "parks.csv", "energy-open.csv",
            "soh.csv", "usable.csv", "odometer-tenth.csv"
    };

    private BatteryDataHub() { }

    static synchronized void acquire(Context context) {
        if (users++ > 0) return;
        Context app = context.getApplicationContext();
        appContext = app;
        I18n.init(app);
        VehicleProfile.init(app);
        startChannels(app);
        if (VehicleProfile.usesEvccOnlySignals()) return;
        VehicleBatteryReader owner = reader;
        // Static CarPropertyManager reads can wait for the car service. The activity never waits for this probe.
        new Thread(() -> {
            String value = CarProps.infoModel(app);
            synchronized (BatteryDataHub.class) {
                if (owner == reader) observeInfoModel(app, value);
            }
        }, "Catfish-model").start();
    }

    static File historyDir(Context context) {
        return new File(context.getFilesDir(), historyFolder(VehicleProfile.route(), context.getPackageName(), TcamChannel.isActive()));
    }

    static File baseHistoryDir(Context context) {
        return new File(context.getFilesDir(), historyFolder(VehicleProfile.route(), context.getPackageName(), false));
    }

    // Each existing package retains its original data when updated. A different protocol gets its own open sessions.
    static String historyFolder(VehicleProfile.Route route, String packageName) {
        return historyFolder(route, packageName, false);
    }

    /** TCAM mode uses its own sibling folder so TCAM and non-TCAM histories/calculations never mix. */
    static String historyFolder(VehicleProfile.Route route, String packageName, boolean tcamActive) {
        boolean originalDx11 = "com.catfish.battery.lynk08".equals(packageName);
        String base;
        if (route == VehicleProfile.Route.UNMATCHED) base = "battery-history-unmatched";
        else if (route == VehicleProfile.Route.E22H) base = "battery-history-e22h";
        else if ((route == VehicleProfile.Route.DX11) == originalDx11) base = "battery-history";
        else base = route == VehicleProfile.Route.DX11 ? "battery-history-dx11" : "battery-history-e245";
        return tcamActive ? base + "-tcam" : base;
    }

    private static void copySettingsIfMissing(File fromDir, File toDir) {
        File src = new File(fromDir, "battery-settings.json");
        File dst = new File(toDir, "battery-settings.json");
        if (!src.isFile() || dst.isFile()) return;
        try {
            toDir.mkdirs();
            java.nio.file.Files.copy(src.toPath(), dst.toPath());
        } catch (java.io.IOException ignored) { }
    }

    private static void mirrorSettingsToSibling(Context app, String settingsJson) {
        if (app == null || settingsJson == null) return;
        File sibling = new File(app.getFilesDir(),
                historyFolder(VehicleProfile.route(), app.getPackageName(), !activeTcamStorage));
        if (!sibling.isDirectory()) return;
        try {
            File target = new File(sibling, "battery-settings.json");
            File tmp = new File(sibling, "battery-settings.json.tmp");
            java.nio.file.Files.write(tmp.toPath(), settingsJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            java.nio.file.Files.move(tmp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.io.IOException ignored) { }
    }

    private static void startChannels(Context app) {
        EvccApiChannel.init(app);
        TcamChannel.init(app);
        VehicleProfile.reloadPackForCurrentMode();
        reader = new VehicleBatteryReader(app);
        CarSignals.carCurrentGear = VehicleProfile.usesEvccOnlySignals() ? null : SohRecorder.carCurrentGear(app);
        CarSignals.carGear = VehicleProfile.usesEvccOnlySignals() ? null : SohRecorder.carGear(app);
        // the gRPC stream never pushes RANGE_REMAINING: read it through CarPropertyManager every 20 s
        if (VehicleProfile.usesE245Protocols()) reader.setRangeProbe(SohRecorder.carRange(app));
        startStorageLocked(app);
    }

    private static void startStorageLocked(Context app) {
        activeTcamStorage = TcamChannel.isActive();
        File baseDir = baseHistoryDir(app);
        File dir = historyDir(app);
        if (activeTcamStorage) copySettingsIfMissing(baseDir, dir);
        doipEnabled = app.getSharedPreferences(PREF_UI, Context.MODE_PRIVATE).getBoolean(PREF_DOIP_ENABLED, true);
        doipProtocolMismatch = false;
        doipFile = new File(dir, "doip-latest.json");
        latestDoip = doipEnabled && VehicleProfile.becmSohReadable() ? DoipSnapshot.load(doipFile) : null;
        logger = new BatteryLogger(dir, reader);
        ledger = new EnergyLedger(dir);
        logger.ledger = ledger;
        logger.onAlert = soc -> announce(app, soc);
        // a finished charge: ask for the amount paid and the charger's kWh, when the driver turned that on
        BatteryLogger asking = logger;
        logger.onSessionClosed = start -> { if (asking.askAfterCharge()) ChargePrompt.closed(app, start); };
        logger.start();
        java.util.function.Supplier<Integer> gearSupplier = () -> {
            double g = CarSignals.value(CarSignals.Q.GEAR);
            return Double.isFinite(g) ? (int) Math.round(g) : null;
        };
        soh = new SohRecorder(dir, gearSupplier,
                () -> {
                    Double evccSoh = EvccApiChannel.bmsSohPct();
                    if (evccSoh != null) return evccSoh;
                    return VehicleProfile.usesE245CanLayout() ? Double.valueOf(SohRecorder.fetchEgyCdn()) : null;
                });
        soh.setOdometer(() -> CarSignals.value(CarSignals.Q.ODOMETER));
        VehicleBatteryReader cellsFrom = reader;
        soh.setCellDiff(() -> {
            VehicleBatteryReader.Snapshot s = cellsFrom.read();
            Long max = BatteryLogger.cellMv(s.cells, s.cellMaxV, true), min = BatteryLogger.cellMv(s.cells, s.cellMinV, false);
            Long diff = BatteryLogger.cellDiffMv(s.cells, max, min);
            return diff == null ? Double.NaN : diff.doubleValue();
        });
        if (VehicleProfile.usesE245Protocols()) soh.start();
        // the BMS's energy left and usable window from EVCC (when enabled) or CAN (canspi, subscribe-only)
        energy = new PackEnergy(dir, gearSupplier,
                () -> cellsFrom.read().soc);
        if (VehicleProfile.usesE245Protocols()) energy.start();
    }

    private static void stopStorageLocked() {
        if (logger != null) logger.stop();
        if (soh != null) soh.stop();
        if (energy != null) energy.stop();
        if (ledger != null) ledger.saveOpen();
        logger = null;
        soh = null;
        energy = null;
        ledger = null;
        latestDoip = null;
        doipFile = null;
    }

    /** Switches storage and learned pack estimates atomically when TCAM mode toggles so TCAM and non-TCAM never mix. */
    static synchronized void onTcamModeChanged(Context context) {
        Context app = context != null ? context.getApplicationContext() : appContext;
        if (app == null || users <= 0 || reader == null) {
            VehicleProfile.reloadPackForCurrentMode();
            return;
        }
        boolean wantTcam = TcamChannel.isActive();
        if (wantTcam == activeTcamStorage) return;
        stopStorageLocked();
        VehicleProfile.reloadPackForCurrentMode();
        startStorageLocked(app);
    }

    /** Records live TCAM SOH and BMS usable window into the isolated TCAM history for the Health page curves. */
    static synchronized void onTcamTelemetry(TcamSnapshot snap, boolean live15s) {
        if (snap == null || !TcamChannel.isActive() || !activeTcamStorage) return;
        if (Double.isFinite(snap.socLimMinPct) && Double.isFinite(snap.socLimMaxPct)) {
            VehicleProfile.observeSocWindow(snap.socLimMinPct, snap.socLimMaxPct);
        }
        if (!live15s) return;
        long ts = snap.timestampMs > 0 ? snap.timestampMs : System.currentTimeMillis();
        if (soh != null && Double.isFinite(snap.sohPct)) {
            double odo = CarSignals.value(CarSignals.Q.ODOMETER);
            if (!Double.isFinite(odo) && Double.isFinite(snap.odometerKm)) odo = snap.odometerKm;
            double diff = snap.cellDiffMv();
            soh.recordTcam(ts, snap.sohPct, odo, diff);
        }
        if (energy != null && Double.isFinite(snap.energyLeftWh) && Double.isFinite(snap.energyRoomWh)) {
            energy.recordTcam(ts, snap.energyLeftWh + snap.energyRoomWh, snap.bmsSocPct, snap.hvTempAvgC);
        }
    }

    /** True when pre-TCAM (non-TCAM) history files or learned estimates exist and can be offered for cleanup. */
    static boolean hasPreTcamHistory(Context context) {
        Context app = context != null ? context.getApplicationContext() : appContext;
        if (app == null) return false;
        if (VehicleProfile.hasNonTcamLearnedPrefs()) return true;
        File baseDir = baseHistoryDir(app);
        if (!baseDir.isDirectory()) return false;
        for (String name : PRE_TCAM_HISTORY_FILES) {
            File f = new File(baseDir, name);
            if (f.isFile() && f.length() > 0L) return true;
        }
        return false;
    }

    /**
     * Deletes pre-TCAM inaccurate history files and non-TCAM learned estimates after explicit user confirmation.
     * Always preserves battery-settings.json (chargers, prices, currency, alert SOC) and TCAM credentials/data.
     */
    static synchronized void clearPreTcamHistory(Context context) {
        Context app = context != null ? context.getApplicationContext() : appContext;
        if (app == null) return;
        boolean wasBaseActive = !activeTcamStorage && users > 0;
        if (wasBaseActive) stopStorageLocked();
        File baseDir = baseHistoryDir(app);
        if (baseDir.isDirectory()) {
            for (String name : PRE_TCAM_HISTORY_FILES) {
                new File(baseDir, name).delete();
            }
        }
        VehicleProfile.clearNonTcamLearnedPrefs();
        if (wasBaseActive && reader != null) startStorageLocked(app);
    }

    /** The charge alert: a toast over whatever is on screen, and a notification that stays until read. */
    private static void announce(Context app, int soc) {
        String text = I18n.f("Battery charged to %d %%", soc);
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show());
        try {
            android.app.NotificationManager nm = app.getSystemService(android.app.NotificationManager.class);
            nm.createNotificationChannel(new android.app.NotificationChannel("battery_alert", I18n.t("Charge alert"),
                    android.app.NotificationManager.IMPORTANCE_HIGH));
            nm.notify(9003, new android.app.Notification.Builder(app, "battery_alert")
                    .setSmallIcon(android.R.drawable.ic_lock_idle_charging).setContentTitle(text)
                    .setAutoCancel(true).build());
        } catch (RuntimeException e) {
            android.util.Log.e("CatfishBattery", "Charge alert notification failed", e);
        }
    }

    static synchronized void release() {
        if (users == 0 || --users > 0) return;
        stopChannels();
    }

    private static void stopChannels() {
        stopStorageLocked();
        if (reader != null) reader.close();
        VhalStream.shutdownShared();
        EvccApiChannel.stop();
        TcamChannel.stop();
        reader = null;
    }

    /** Switches vehicle polling/decoding between responsive foreground mode and lightweight background cadence. */
    static void onForegroundChanged(boolean visible) {
        VehicleBatteryReader r;
        synchronized (BatteryDataHub.class) {
            if (users <= 0) return;
            r = reader;
        }
        EvccApiChannel.onForegroundChanged(visible);
        TcamChannel.onForegroundChanged(visible);
        NativeCanFallback.onForegroundChanged(visible);
        if (r != null) r.onForegroundChanged(visible);
    }

    /** Debounced wake hook after head-unit STR deep sleep / screen-on / power-connected events. */
    static void onSystemWake(String reason) {
        if (!BackgroundMonitor.claimWakeNudge(android.os.SystemClock.elapsedRealtime())) return;
        synchronized (BatteryDataHub.class) {
            if (users <= 0) return;
        }
        android.util.Log.i("CatfishBattery", "System wake check (" + reason + ")");
        EvccApiChannel.onSystemWake();
        TcamChannel.onSystemWake();
        VhalStream.onSystemWake();
        NativeCanFallback.onForegroundChanged(BackgroundMonitor.isUiVisible());
    }

    /** Stop old subscriptions before changing the protocol, retaining the service/activity reference count. */
    static synchronized boolean selectVehicle(Context context, String name) {
        VehicleProfile.Model choice = VehicleProfile.modelOf(name);
        VehicleProfile.Route target = VehicleProfile.routeFor(VehicleProfile.detectedModel(), choice);
        return changeProfile(context, target, choice == null ? VehicleProfile.detectedModel() : choice,
                () -> VehicleProfile.save(context, name));
    }

    static void observeEvccModel(Context app, String value) {
        // The channel worker must finish its current callback before a profile change retires its session.
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            synchronized (BatteryDataHub.class) {
                if (users > 0 && EvccApiChannel.confirmsInfoModel(value)) observeInfoModel(app, value);
            }
        });
    }

    private static void observeInfoModel(Context app, String value) {
        if (value == null || value.isEmpty()) return;
        VehicleProfile.Identification found = VehicleProfile.identify(android.os.Build.MODEL, android.os.Build.PRODUCT, value);
        if (!VehicleProfile.acceptsIdentity(found)) return;
        VehicleProfile.Route target = VehicleProfile.routeFor(found.model, VehicleProfile.manualChoice(), found.familyNameOnly);
        changeProfile(app, target, VehicleProfile.manualChoice() == null ? found.model : VehicleProfile.manualChoice(),
                () -> VehicleProfile.applyIdentity(found));
    }

    static boolean needsChannelRestart(VehicleProfile.Route target, VehicleProfile.Model model) {
        return target != VehicleProfile.route() || model != VehicleProfile.model();
    }

    private static boolean changeProfile(Context app, VehicleProfile.Route target, VehicleProfile.Model model, Runnable apply) {
        boolean changed = needsChannelRestart(target, model);
        if (changed && users > 0) stopChannels();
        apply.run();
        if (changed && users > 0) startChannels(app.getApplicationContext());
        return changed;
    }

    static boolean isDoipEnabled() { return doipEnabled; }

    static boolean isDoipActiveForVehicle() { return doipEnabled && VehicleProfile.becmSohReadable(); }

    static boolean isDoipProtocolMismatch() { return doipProtocolMismatch; }

    /** Instant manual switch for the 13400 DoIP channel; turning off restores pure EVCC/APVP/VHAL/CAN at once. */
    static synchronized void setDoipEnabled(Context context, boolean enabled) {
        doipEnabled = enabled;
        doipProtocolMismatch = false;
        Context app = context != null ? context.getApplicationContext() : appContext;
        if (app != null) {
            app.getSharedPreferences(PREF_UI, Context.MODE_PRIVATE).edit().putBoolean(PREF_DOIP_ENABLED, enabled).apply();
        }
        if (!enabled) {
            latestDoip = null;
            return;
        }
        if (VehicleProfile.becmSohReadable()) {
            if (doipFile != null) latestDoip = DoipSnapshot.load(doipFile);
            if (soh != null) soh.resetDoipBackoff();
            readBecmSohIfDue();
        }
    }

    /** Called whenever the app opens: reads the low-frequency DoIP checkup in Park (60 s anti-spam debounce). */
    static synchronized void readBecmSohIfDue() {
        if (soh == null || !isDoipActiveForVehicle()) return;
        Context app = appContext;
        File file = doipFile;
        soh.runDoipCheckup(() -> BecmSoh.readDiagnostics(app), snap -> {
            if (!doipEnabled) return;
            doipProtocolMismatch = false;
            latestDoip = snap;
            observeDoipChemistry(snap);
            if (file != null) snap.save(file);
        }, false);
    }

    /** Health page "read now": forces a fresh DoIP checkup in Park and records SOH. */
    static synchronized void readBecmSohNow() {
        if (soh == null || !isDoipActiveForVehicle()) return;
        Context app = appContext;
        File file = doipFile;
        soh.runDoipCheckup(() -> BecmSoh.readDiagnostics(app), snap -> {
            if (!doipEnabled) return;
            doipProtocolMismatch = false;
            latestDoip = snap;
            observeDoipChemistry(snap);
            if (file != null) snap.save(file);
        }, true);
    }

    private static void observeDoipChemistry(DoipSnapshot snap) {
        if (snap == null || snap.cellVoltagesMv == null || snap.cellVoltagesMv.length < CellChemistry.MIN_TOTAL_CELLS) return;
        int seen = VehicleProfile.seenCells();
        if (seen <= 0 || snap.cellVoltagesMv.length == seen) {
            VehicleProfile.observeCellVoltages(snap.cellVoltagesMv);
        }
    }

    static DoipSnapshot latestDoip() {
        return isDoipActiveForVehicle() && !doipProtocolMismatch ? latestDoip : null;
    }

    static VehicleBatteryReader reader() { return reader; }
    static synchronized BatteryLogger logger() { return logger; }
    static synchronized SohRecorder soh() { return soh; }
    static synchronized PackEnergy energy() { return energy; }
    static synchronized EnergyLedger ledger() { return ledger; }

    /** The BMS usable-window history (once per park) for the Health page; empty when nothing holds the hub. */
    static java.util.List<PackEnergy.Entry> usableEntries() {
        if (!VehicleProfile.usesE245Protocols() && !TcamChannel.isActive()) return java.util.Collections.emptyList();
        PackEnergy e = energy();
        return e == null ? new java.util.ArrayList<>() : e.entries();
    }

    /** SOH history for the Health page, oldest first; empty when nothing holds the hub. */
    static java.util.List<SohRecorder.Entry> sohEntries() {
        if (!VehicleProfile.usesE245Protocols() && !TcamChannel.isActive()) return java.util.Collections.emptyList();
        SohRecorder s = soh();
        return s == null ? new java.util.ArrayList<>() : s.entries();
    }

    /** JSON for the pages' 1 s poll, with the saved energy totals; an offline snapshot when nothing holds the hub. */
    static String dataJson() {
        VehicleBatteryReader r = reader();
        BatteryLogger l = logger();
        String json = r == null ? "{\"streamConnected\":false,\"cells\":[]}" : r.read().toJson();
        // lastUpdatedMs lets the page tell a live reading from a stale cached one; read-only, from recorded arrival times.
        long updated = r == null ? 0L : r.lastUpdatedMs();
        json = json.substring(0, json.length() - 1) + ",\"lastUpdatedMs\":" + updated + "}";
        if (l != null) json = json.substring(0, json.length() - 1) + ",\"totals\":" + l.totalsJson() + "}";
        // driving consumption over the last 100 km within 30 days, for the range card's "real" range
        EnergyModel.Recent use = EnergyLedger.recent();
        json = json.substring(0, json.length() - 1) + ",\"energyUse\":{\"whPerKm\":" + (Double.isFinite(use.whPerKm) ? Math.round(use.whPerKm * 10) / 10d : "null")
                + ",\"km\":" + Math.round(use.km) + "}}";
        // every quantity with its source (CarSignals), the BMS's own energy figures and its SOC window, for the pages
        PackEnergy.Reading bms = PackEnergy.latest();
        long now = System.currentTimeMillis();
        Double carSoc;
        if (!VehicleProfile.usesE245Protocols() || VehicleProfile.readsCapiHybridTelemetry()) {
            CarSignals.Value display = CarSignals.get(CarSignals.Q.SOC_DISPLAY);
            carSoc = display.known() ? display.v : null;
        } else {
            Double evCarSoc = EvccApiChannel.useEvcc() ? EvccApiChannel.scalar(CarSignals.TYPE_EV_BATTERY_PERCENTAGE, 0, 100) : null;
            Float nativeCarSoc = VhalStream.floats().get(CarSignals.nativeEvBatteryPctId());
            carSoc = evCarSoc != null ? evCarSoc : (nativeCarSoc == null || !Float.isFinite(nativeCarSoc) ? null : nativeCarSoc.doubleValue());
        }
        json = json.substring(0, json.length() - 1) + ",\"socCar\":" + (carSoc == null ? "null" : carSoc)
                + ",\"dataChannel\":\"" + EvccApiChannel.modeName() + "\""
                + ",\"signals\":" + CarSignals.valuesJson()
                + ",\"bms\":" + bmsJson(bms, now)
                + ",\"socWindow\":" + (Double.isFinite(VehicleProfile.socWindowMin())
                        ? "{\"min\":" + VehicleProfile.socWindowMin() + ",\"max\":" + VehicleProfile.socWindowMax() + "}" : "null") + "}";
        DoipSnapshot activeDoip = isDoipActiveForVehicle() ? latestDoip : null;
        TcamSnapshot activeTcam = TcamChannel.latestFresh();
        SohRecorder s = soh();
        if (s == null) return TcamFusion.apply(applyDoipSafe(json, activeDoip, now, false), activeTcam, now);
        Integer gear = s.gearNow(now);
        boolean includeSoh = VehicleProfile.usesE245Protocols() || TcamChannel.isActive();
        String out = json.substring(0, json.length() - 1) + ",\"soh\":" + (includeSoh ? s.json() : "null") + ",\"gear\":" + gear
                + ",\"leftParkMs\":" + s.trip.leftParkMs() + "}";
        boolean parked = gear != null && gear == SohRecorder.GEAR_PARK;
        return TcamFusion.apply(applyDoipSafe(out, activeDoip, now, parked), activeTcam, now);
    }

    private static String bmsJson(PackEnergy.Reading bms, long now) {
        double sohPower = bms != null && Double.isFinite(bms.sohPowerPct) ? bms.sohPowerPct : PackEnergy.sohPowerPct(now);
        String sohPowerSrc = Double.isFinite(sohPower) ? PackEnergy.sohPowerSource(now) : "";
        double totChrgCap = PackEnergy.totChrgCapAh(now);
        double totDchaCap = PackEnergy.totDchaCapAh(now);
        double totChrgEgy = PackEnergy.totChrgEgyWh(now);
        double totDchaEgy = PackEnergy.totDchaEgyWh(now);
        double cycles = PackEnergy.equivCycles(totDchaCap, totChrgCap, VehicleProfile.capacityAh());
        if (bms == null && !Double.isFinite(sohPower) && !Double.isFinite(totChrgCap) && !Double.isFinite(totDchaCap)
                && !Double.isFinite(totChrgEgy) && !Double.isFinite(totDchaEgy)) {
            return "null";
        }
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            if (bms != null) {
                o.put("leftWh", Math.round(bms.leftWh));
                o.put("roomWh", Math.round(bms.roomWh));
                o.put("sohPct", Double.isFinite(bms.sohPct) ? bms.sohPct : org.json.JSONObject.NULL);
                o.put("ageMs", now - bms.atMs);
            }
            if (Double.isFinite(sohPower)) {
                o.put("sohPowerPct", sohPower);
                if (!sohPowerSrc.isEmpty()) o.put("sohPowerSource", sohPowerSrc);
            }
            if (Double.isFinite(totChrgCap)) o.put("totChrgCapAh", totChrgCap);
            if (Double.isFinite(totDchaCap)) o.put("totDchaCapAh", totDchaCap);
            if (Double.isFinite(totChrgEgy)) o.put("totChrgEgyWh", totChrgEgy);
            if (Double.isFinite(totDchaEgy)) o.put("totDchaEgyWh", totDchaEgy);
            if (Double.isFinite(cycles)) o.put("equivCycles", cycles);
            return o.toString();
        } catch (org.json.JSONException e) {
            return "null";
        }
    }

    private static String applyDoipSafe(String rawJson, DoipSnapshot snap, long nowMs, boolean parked) {
        if (snap == null || !snap.hasAny()) return rawJson;
        try {
            org.json.JSONObject root = new org.json.JSONObject(rawJson);
            DoipFusion.Validation v = DoipFusion.apply(root, snap, nowMs, parked);
            if (v != null && v.protocolMismatch) {
                doipProtocolMismatch = true;
                return rawJson;
            }
            return root.toString();
        } catch (Exception ignored) {
            return rawJson;
        }
    }

    static void resetTotals() {
        BatteryLogger l = logger();
        if (l != null) l.resetTotals(System.currentTimeMillis());
    }

    static String historyJson(String range) {
        BatteryLogger l = logger();
        long hours = "1h".equals(range) ? 1L : "6h".equals(range) ? 6L : "7d".equals(range) ? 168L : "30d".equals(range) ? 720L : 24L;
        return l == null ? "{\"points\":[],\"sessions\":[],\"live\":null,\"stats\":{}}"
                : l.historyJson(System.currentTimeMillis() - hours * 3600000L, 600);
    }

    static String sessionsJson() {
        BatteryLogger l = logger();
        return l == null ? "{\"sessions\":[],\"live\":null}" : l.sessionsJson();
    }

    static String settingsJson() {
        BatteryLogger l = logger();
        return l == null ? "{\"saved\":false,\"settings\":" + BatterySettings.clean(null) + "}" : l.settingsJson();
    }

    /** Saves the settings a page sent, cleaned; the clean copy comes back. */
    static String saveSettings(String raw) {
        BatteryLogger l = logger();
        if (l == null) throw new IllegalStateException("The battery logger is not running.");
        String reply = l.saveSettings(raw);
        try {
            org.json.JSONObject parsed = new org.json.JSONObject(reply);
            org.json.JSONObject clean = parsed.optJSONObject("settings");
            if (clean != null) mirrorSettingsToSibling(appContext, clean.toString());
        } catch (org.json.JSONException ignored) { }
        return reply;
    }

    /** What the driver typed for a charge: the amount paid and the kWh the charger showed (NaN = left empty). */
    static void setEntry(long start, double paid, double meterKwh) {
        BatteryLogger l = logger();
        if (l == null) throw new IllegalStateException("The battery logger is not running.");
        l.setEntry(start, paid, meterKwh, System.currentTimeMillis());
    }

    static void clearEntry(long start) {
        BatteryLogger l = logger();
        if (l == null) throw new IllegalStateException("The battery logger is not running.");
        l.clearEntry(start, System.currentTimeMillis());
    }

    /**
     * Writes the full history export (HistoryExport): every stored table, the charges joined with what was typed, the
     * settings, the vehicle and the current readings.
     */
    static void writeHistory(java.io.Writer out) throws java.io.IOException {
        BatteryLogger l = logger();
        if (l == null) throw new java.io.IOException("The battery logger is not running.");
        java.util.TimeZone tz = java.util.TimeZone.getDefault();
        try {
            org.json.JSONObject sessions = new org.json.JSONObject(l.sessionsJson());
            org.json.JSONObject settings = new org.json.JSONObject(l.settingsJson()).optJSONObject("settings");
            org.json.JSONArray list = sessions.optJSONArray("sessions");
            ChargingCost cost = ChargeStats.measured(new ChargingCost(settings, tz), ChargeStats.list(list));
            long now = System.currentTimeMillis();
            org.json.JSONObject meta = new org.json.JSONObject()
                    .put("app", "Catfish Battery " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
                    .put("exportedAt", now).put("exportedAtLocal", HistoryExport.stamp(now, tz)).put("timeZone", tz.getID())
                    .put("language", I18n.zh() ? "zh" : "en")
                    .put("vehicle", new org.json.JSONObject().put("model", VehicleProfile.title())
                            .put("pack", VehicleProfile.packSummary()).put("usableWh", VehicleProfile.usableWh() > 0 ? VehicleProfile.usableWh() : org.json.JSONObject.NULL)
                            .put("socWindowMin", Double.isFinite(VehicleProfile.socWindowMin()) ? VehicleProfile.socWindowMin() : null)
                            .put("socWindowMax", Double.isFinite(VehicleProfile.socWindowMax()) ? VehicleProfile.socWindowMax() : null))
                    .put("current", new org.json.JSONObject(dataJson()))
                    .put("chargingNow", sessions.opt("live"));
            HistoryExport.write(out, l.dir(), meta, settings, list, cost, tz);
        } catch (org.json.JSONException e) {
            throw new java.io.IOException(e);
        }
    }

    /** The driver's pick of charger for the charge that started at {@code start}; empty goes back to the default. */
    static void setCharger(String start, String charger) {
        BatteryLogger l = logger();
        if (l == null) throw new IllegalStateException("The battery logger is not running.");
        l.setCharger(Long.parseLong(start), charger == null ? "" : charger);
    }
}
