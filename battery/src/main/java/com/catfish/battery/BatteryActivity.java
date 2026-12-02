package com.catfish.battery;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.json.JSONObject;

/**
 * The battery pages (Status / Charging / History / Health / Settings) as native views under the native tab bar. Status gets
 * BatteryDataHub.dataJson() once a second while shown, read on a background thread; Charging and History refresh every
 * 30 s and Settings when shown, as the WebView pages polled. Day/night changes recreate the activity (resolved colours
 * do not update on existing views); the selected page survives the recreate.
 */
public final class BatteryActivity extends Activity {
    private static final String TAG = "CatfishBattery";
    private static final String[] PAGES = { "status", "energy", "charging", "history", "health", "data", "settings" };
    private static final int SLOW_REFRESH_S = 30;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Button[] tabs;
    private android.widget.TextView vehicleTitle;
    private View[] pages;
    private StatusPage status;
    private ChargingPage charging;
    private HistoryPage history;
    private HealthPage health;
    private DataPage dataPage;
    private EnergyPage energy;
    private SettingsPage settings;
    private volatile String page = "status";
    private volatile boolean resumed;
    /** The EVCC authorization prompt was shown since the app opened (once per opening, not on every resume). */
    private volatile boolean evccPromptShown;
    private android.app.AlertDialog evccPrompt;
    private ScheduledExecutorService poller;
    private ScheduledFuture<?> tick;
    private int ticks;
    private volatile VehicleProfile.Route displayedRoute;

    private static final String CAR_ENERGY = "android.car.permission.CAR_ENERGY";

    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(I18n.wrap(base));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        BatteryService.start(this);
        BatteryDataHub.acquire(this);
        // range (RANGE_REMAINING) needs the car's energy permission; ask once, the range probe picks it up when granted
        if (checkSelfPermission(CAR_ENERGY) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { CAR_ENERGY }, 1);
        }
        setContentView(R.layout.activity_battery);
        if (state != null) page = state.getString("page", page);
        if (state != null) evccPromptShown = state.getBoolean("evccPromptShown", false);
        else page = requestedPage(getIntent(), page);
        vehicleTitle = findViewById(R.id.vehicle_title);
        updateVehicleTitle();
        tabs = new Button[] { findViewById(R.id.battery_tab_status), findViewById(R.id.battery_tab_energy), findViewById(R.id.battery_tab_charging),
                findViewById(R.id.battery_tab_history), findViewById(R.id.battery_tab_health), findViewById(R.id.battery_tab_data),
                findViewById(R.id.battery_tab_settings) };
        displayedRoute = VehicleProfile.route();
        status = new StatusPage(this);
        energy = new EnergyPage(this);
        charging = new ChargingPage(this);
        history = new HistoryPage(this);
        health = new HealthPage(this);
        dataPage = new DataPage(this);
        settings = new SettingsPage(this);
        pages = new View[] { status, energy, charging, history, health, dataPage, settings };
        FrameLayout slot = findViewById(R.id.battery_page_slot);
        for (View p : pages) {
            p.setVisibility(View.GONE);
            slot.addView(p, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        for (int i = 0; i < tabs.length; i++) {
            final String name = PAGES[i];
            tabs[i].setOnClickListener(v -> select(name));
        }
        // no SOH or BMS energy history on this car: no Health page (the tabs share the bar)
        if (!VehicleProfile.showsHealthPage()) {
            tabs[java.util.Arrays.asList(PAGES).indexOf("health")].setVisibility(View.GONE);
            if ("health".equals(page)) page = "status";
        }
        show(page);
        if (getIntent() != null && getIntent().getStringExtra("view") != null) showView(getIntent().getStringExtra("view"));
        openRequestedEntry(getIntent());
    }

    /** "am start ... -e page settings|energy|…" opens that tab (and "-e view cells" the Cells view); unknown names are ignored. */
    /** "-e view schematic|cells" for Status, "simple|expert" for Health, "export" for Data (its Export button),
     *  "vehicle|connection|region|prefs|chargers|totals|about" for Settings (emulator and car checks; taps do not reach). */
    private void showView(String view) {
        if ("export".equals(view)) dataPage.export();
        else if ("export-history".equals(view)) dataPage.exportHistory();
        else if ("simple".equals(view) || "expert".equals(view)) health.showView(view);
        else if (java.util.Arrays.asList(SettingsPage.VIEWS).contains(view)) settings.showView(view);
        else status.showView(view);
    }

    // ---- the charge form: from History, Charging, the charge-end prompt and its notification ----

    /** The charge the charge-end prompt is waiting on, if any, while this window is in front. */
    void checkChargePrompt() {
        long start = ChargePrompt.pending(this);
        if (start > 0 && resumed && !ChargeEntryDialog.showing(this)) openChargeEntry(start, true);
    }

    /** "-e entry &lt;start ms&gt;" (car and emulator checks) opens that charge's form; the notification's own charge is left to the prompt. */
    private void openRequestedEntry(android.content.Intent intent) {
        String entry = intent == null ? null : intent.getStringExtra("entry");
        if (entry == null) return;
        try {
            long start = Long.parseLong(entry.trim());
            if (start != ChargePrompt.pending(this)) openChargeEntry(start, false);
        } catch (NumberFormatException ignored) { }
    }

    /** The form for the charge that started at {@code start}; sessions and prices are read off the UI thread. */
    void openChargeEntry(long start, boolean prompted) {
        ChargingUi.background(() -> {
            HistoryModel m;
            try {
                JSONObject data = new JSONObject(BatteryDataHub.sessionsJson());
                JSONObject settings = new JSONObject(BatteryDataHub.settingsJson()).optJSONObject("settings");
                java.util.TimeZone tz = java.util.TimeZone.getDefault();
                m = new HistoryModel(data, new ChargingCost(settings, tz), System.currentTimeMillis(), tz);
            } catch (Exception e) {
                Log.e(TAG, "Charge form data unavailable", e);
                m = null;
            }
            final HistoryModel model = m;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || model == null) return;
                HistoryModel.Row live = model.liveRow();
                JSONObject s = model.session(start);
                if (s == null || live != null && live.start == start) {
                    if (prompted) ChargePrompt.clear(this);
                    else if (s != null) android.widget.Toast.makeText(this, I18n.t("Fill it in once the charge has ended"),
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                ChargeEntryDialog.show(this, s, model.picker(start), model.cost(), prompted, this::chargeEntryChanged);
            });
        });
    }

    /** A charge's typed values or charger changed: the pages that show them read them again. */
    private void chargeEntryChanged() {
        history.reload();
        charging.reload();
    }

    private static String requestedPage(android.content.Intent intent, String fallback) {
        String asked = intent == null ? null : intent.getStringExtra("page");
        for (String p : PAGES) if (p.equals(asked)) return p;
        return fallback;
    }

    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        String asked = requestedPage(intent, null);
        if (asked != null) select(asked);
        if (intent != null && intent.getStringExtra("view") != null) showView(intent.getStringExtra("view"));
        openRequestedEntry(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        EvccApiChannel.onAppResume();
        BatteryDataHub.readBecmSohIfDue();
        poller = Executors.newSingleThreadScheduledExecutor();
        setPageVisible(page, true);
        ticks = 0;
        tick = poller.scheduleWithFixedDelay(this::onTick, 0, 1, TimeUnit.SECONDS);
        ChargePrompt.front = new java.lang.ref.WeakReference<>(this);
        checkChargePrompt();
    }

    /**
     * EVCC Open API is the data channel but EVCC has not authorized the app: say so once per opening and offer the way
     * to EVCC's authorization (Settings > Data connection has the same button). The app reads through its built-in
     * channels meanwhile; on returning, onResume retries the connection.
     */
    private void promptEvccAuthorization() {
        if (evccPromptShown || !resumed || isFinishing() || !EvccApiChannel.needsAuthorization()) return;
        evccPromptShown = true;
        evccPrompt = new android.app.AlertDialog.Builder(this)
                .setTitle(I18n.t("EVCC Open API is not authorized"))
                .setMessage(I18n.t("The data channel is EVCC Open API, but EVCC has not authorized this app to read. Until then the app reads through its built-in channels. Tap Authorize in EVCC, enable Read-only (or Standard) permission and save, then return here."))
                .setPositiveButton(I18n.t("Authorize in EVCC"), (d, w) -> {
                    if (!EvccApiChannel.openAuthorization(this))
                        android.widget.Toast.makeText(this, I18n.t("EVCC is not installed or does not support direct authorization"),
                                android.widget.Toast.LENGTH_LONG).show();
                })
                .setNegativeButton(I18n.t("Later"), null)
                .create();
        evccPrompt.show();
    }

    @Override protected void onPause() {
        resumed = false;
        ChargePrompt.front = null;
        if (tick != null) tick.cancel(false);
        if (poller != null) poller.shutdownNow();
        poller = null;
        setPageVisible(page, false);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("page", page);
        out.putBoolean("evccPromptShown", evccPromptShown); // a recreate (language, vehicle) does not prompt again
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        // Reinflate native chrome and pages: resolved day/night colours do not update on existing Views.
        recreate();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (evccPrompt != null && evccPrompt.isShowing()) evccPrompt.dismiss();
        BatteryDataHub.release();
        super.onDestroy();
    }

    private void select(String name) {
        if (name.equals(page)) return;
        if ("health".equals(name) && !VehicleProfile.showsHealthPage()) return;
        if (resumed) setPageVisible(page, false);
        page = name;
        show(name);
        if (resumed) {
            setPageVisible(name, true);
            ticks = 0;
            if ("status".equals(name) && poller != null) poller.execute(this::pollStatus);
        }
    }

    private void show(String name) {
        for (int i = 0; i < PAGES.length; i++) {
            boolean on = PAGES[i].equals(name);
            pages[i].setVisibility(on ? View.VISIBLE : View.GONE);
            tabs[i].setSelected(on);
        }
    }

    private void setPageVisible(String name, boolean visible) {
        switch (name) {
            case "energy": energy.setVisibleNow(visible); break;
            case "charging": charging.setVisibleNow(visible); if (visible) charging.refresh(); break;
            case "history": history.setVisibleNow(visible); if (visible) history.refresh(); break;
            case "health": health.setVisibleNow(visible); if (visible) health.refresh(); break;
            case "data": dataPage.setVisibleNow(visible); break;
            case "settings": settings.setVisibleNow(visible); if (visible) settings.refresh(); break;
            default: status.setVisibleNow(visible); break;
        }
    }

    /** Background thread, once a second while resumed. */
    private void onTick() {
        if (displayedRoute != VehicleProfile.route()) {
            main.post(() -> {
                if (!resumed || displayedRoute == VehicleProfile.route()) return;
                displayedRoute = VehicleProfile.route();
                recreate();
            });
            return;
        }
        // EVCC connects in the background: the prompt waits for its answer, then shows once
        if (!evccPromptShown && EvccApiChannel.needsAuthorization()) main.post(this::promptEvccAuthorization);
        String now = page;
        if ("status".equals(now)) {
            pollStatus();
            return;
        }
        main.post(() -> {
            updateVehicleTitle();
            if (!resumed || !now.equals(page) || ++ticks < SLOW_REFRESH_S) return;
            ticks = 0;
            if ("charging".equals(now)) charging.refresh();
            else if ("history".equals(now)) history.refresh();
        });
    }

    private void pollStatus() {
        JSONObject data;
        try {
            data = new JSONObject(BatteryDataHub.dataJson());
        } catch (Exception e) {
            Log.e(TAG, "Battery data unavailable", e);
            data = offline();
        }
        final JSONObject snapshot = data;
        main.post(() -> {
            updateVehicleTitle(); // the model can change once the car reports it
            if (resumed && "status".equals(page)) status.refresh(snapshot);
        });
    }

    /** "银河 E5" under the app name: the car's name, never only its code (E245). */
    private void updateVehicleTitle() {
        String title = VehicleProfile.title();
        if (vehicleTitle != null && !title.contentEquals(vehicleTitle.getText())) vehicleTitle.setText(title);
    }

    /** Settings changed the language: rebuild every page in it (the selected page survives, as on day/night). */
    void languageChanged() { recreate(); }

    private static JSONObject offline() {
        try {
            return new JSONObject("{\"streamConnected\":false,\"cells\":[]}");
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}
