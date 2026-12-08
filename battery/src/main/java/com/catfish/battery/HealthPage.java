package com.catfish.battery;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.TimeZone;

/**
 * Battery health: the SOH (BECM diagnostics where the car allows it, else the BMS over CAN) and how it falls with time, distance and cell spread (soh.csv). Simple shows the
 * number, a verdict and plain rates; Expert shows the three trend charts and the latest readings. Rates appear only
 * once HealthModel has enough data; before that the page says it is collecting.
 */
final class HealthPage extends FrameLayout {
    private static final String TAG = "CatfishBattery";
    private static final String PREF_VIEW = "health_view";
    private static final int TABLE_ROWS = 6;

    private final ChargingUi ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final TextView simpleTab, expertTab;
    private final View simple, expert;
    private final HealthChartView.Ring ring;
    private final TextView soh, verdict, meta, sohAux, rateKm, rateYear, projection, collectHead, collectBody, sinceNew, kicker, bgNotice;
    private final View rates, collect, sinceKicker, sinceRule, doipCard, tcamCard, tcamCodeRule, tcamCodeRow;
    private final LinearLayout collectMilestones;
    private final LinearLayout[] milestoneBoxes = new LinearLayout[3];
    private final TextView[] milestoneHeads = new TextView[3];
    private final TextView doipMeta, doipVal1, doipNote1, doipVal2, doipNote2, doipVal3, doipNote3, doipVal4, doipNote4;
    private final TextView tcamMeta, tcamCodeVal;
    private final LinearLayout tcamGrid;
    private final LinearLayout collectTrack;
    private final HealthChartView byTime, byKm, byDiff, byUsable;
    private final LinearLayout table;
    private boolean expertShown, visible;
    private long lastDoipTs, lastTcamTs;
    private int lastSohCount = -1;

    HealthPage(Context context) {
        super(context);
        ui = new ChargingUi(context);
        prefs = context.getSharedPreferences("battery_ui", Context.MODE_PRIVATE);
        LinearLayout card = ui.card();
        addView(card, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = ui.row();
        head.setMinimumHeight(ui.dp(76));
        LinearLayout titles = ui.column();
        titles.addView(ui.title("Battery health"));
        kicker = ui.kicker();
        updateKicker(context);
        titles.addView(kicker);
        bgNotice = ui.bgOffNotice();
        titles.addView(bgNotice);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout rail = ui.row();
        rail.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
        rail.setBackground(ui.box(ui.panel, ui.panelEdge, 999));
        simpleTab = toggle("Simple");
        expertTab = toggle("Expert");
        rail.addView(simpleTab);
        rail.addView(ui.space(12, 1));
        rail.addView(expertTab);
        simpleTab.setOnClickListener(v -> showExpert(false));
        expertTab.setOnClickListener(v -> showExpert(true));
        head.addView(rail);
        LinearLayout.LayoutParams headLp = ChargingUi.fillWidth();
        headLp.bottomMargin = ui.dp(24);
        card.addView(head, headLp);

        FrameLayout body = new FrameLayout(context);
        card.addView(body, ChargingUi.fillHeight());

        // Simple: the number on the left, the rates (or the collecting note) on the right
        LinearLayout simpleRow = ui.row();
        simpleRow.setGravity(Gravity.NO_GRAVITY);
        LinearLayout left = ui.column();
        left.setGravity(Gravity.CENTER_HORIZONTAL);
        left.setPadding(ui.dp(28), ui.dp(28), ui.dp(28), ui.dp(28));
        ui.panel(left);
        FrameLayout dial = new FrameLayout(context);
        ring = new HealthChartView.Ring(context, ui);
        dial.addView(ring, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout center = ui.column();
        center.setGravity(Gravity.CENTER);
        soh = ui.big(96, 104);
        verdict = ui.text(30, ui.good, 650);
        center.addView(soh, ChargingUi.wrap());
        center.addView(verdict, ChargingUi.wrap());
        dial.addView(center, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        left.addView(dial, new LinearLayout.LayoutParams(ui.dp(520), 0, 1f));
        meta = ui.text(22, ui.muted, 400);
        meta.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams metaLp = ChargingUi.fillWidth();
        metaLp.topMargin = ui.dp(16);
        left.addView(meta, metaLp);
        sohAux = ui.text(20, ui.text, 550);
        sohAux.setGravity(Gravity.CENTER);
        sohAux.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8));
        sohAux.setBackground(ui.box(ui.panel, ui.panelEdge, 999));
        sohAux.setVisibility(View.GONE);
        LinearLayout.LayoutParams auxLp = ChargingUi.wrap();
        auxLp.topMargin = ui.dp(12);
        left.addView(sohAux, auxLp);
        simpleRow.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        simpleRow.addView(ui.space(24, 1));

        FrameLayout right = new FrameLayout(context);
        LinearLayout rateCol = ui.column();
        rateKm = tile(rateCol, "PER DISTANCE");
        rateYear = tile(rateCol, "PER TIME");
        projection = tile(rateCol, "PROJECTION");
        rates = rateCol;
        right.addView(rateCol, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout collectCol = ui.column();
        collectCol.setGravity(Gravity.CENTER_VERTICAL);
        collectCol.setPadding(ui.dp(32), ui.dp(28), ui.dp(32), ui.dp(28));
        ui.panel(collectCol);
        TextView collectKicker = ui.label(22);
        ChargingUi.set(collectKicker, "COLLECTING DATA");
        collectCol.addView(collectKicker);
        collectHead = ui.big(48, 52);
        collectCol.addView(collectHead, margins(ChargingUi.fillWidth(), 12));
        collectTrack = ui.track(14);
        ((LinearLayout.LayoutParams) collectTrack.getLayoutParams()).topMargin = ui.dp(20);
        collectCol.addView(collectTrack);
        collectBody = ui.text(24, ui.muted, 400);
        ChargingUi.set(collectBody, I18n.f(BatteryDataHub.isDoipActiveForVehicle() ? "A rate needs readings over %d days and at least one SOH change. "
                + "The BECM is read once a day when the app opens in Park."
                : "A rate needs readings over %d days and at least one SOH change.",
                HealthModel.MIN_DAYS));
        collectCol.addView(collectBody, margins(ChargingUi.fillWidth(), 14));
        // Compact 3-step cold-start milestone strip so the 1/30-day collecting fallback reads clearly instead of looking empty
        collectMilestones = ui.row();
        String[][] steps = {
                { "Day 1", "Baseline logged" },
                { "Day 15", "Building span" },
                { "Day 30", "Rate unlocked" }
        };
        for (int i = 0; i < steps.length; i++) {
            if (i > 0) collectMilestones.addView(ui.space(12, 1));
            LinearLayout mb = ui.column();
            mb.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
            mb.setBackground(ui.box(ui.night ? 0x0A4CC9F0 : ui.surface, ui.panelEdge, 14));
            TextView mh = ui.oneLine(ui.text(20, ui.muted, 700));
            ChargingUi.set(mh, steps[i][0]);
            TextView ms = ui.oneLine(ui.text(17, ui.muted2, 400));
            ChargingUi.set(ms, steps[i][1]);
            ms.setPadding(0, ui.dp(4), 0, 0);
            mb.addView(mh);
            mb.addView(ms);
            milestoneBoxes[i] = mb;
            milestoneHeads[i] = mh;
            collectMilestones.addView(mb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        collectCol.addView(collectMilestones, margins(ChargingUi.fillWidth(), 18));
        // a bare View with WRAP_CONTENT height measures to all the space left; keep the divider's own 1 dp height
        sinceRule = ui.divider(false);
        ((LinearLayout.LayoutParams) sinceRule.getLayoutParams()).topMargin = ui.dp(28);
        collectCol.addView(sinceRule);
        TextView sinceLabel = ui.label(22);
        sinceKicker = sinceLabel;
        ChargingUi.set(sinceLabel, "SINCE NEW · ASSUMES 100 % AT 0 KM");
        collectCol.addView(sinceKicker, margins(ChargingUi.fillWidth(), 28));
        sinceNew = ui.text(34, ui.text, 650);
        collectCol.addView(sinceNew, margins(ChargingUi.fillWidth(), 12));
        collect = collectCol;
        right.addView(collectCol, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Optional DoIP deep checkup card: shown only when the vehicle actually returns DoIP checkup metrics;
        // completely GONE on unsupported vehicles so their original Simple view remains unchanged.
        LinearLayout doipPanel = ui.column();
        doipPanel.setPadding(ui.dp(26), ui.dp(22), ui.dp(26), ui.dp(22));
        ui.panel(doipPanel);
        LinearLayout doipHead = ui.row();
        TextView doipTitle = ui.label(21);
        ChargingUi.set(doipTitle, "DOIP DEEP CHECKUP");
        doipHead.addView(doipTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        doipMeta = ui.text(19, ui.muted, 400);
        doipHead.addView(doipMeta, ChargingUi.wrap());
        doipPanel.addView(doipHead, ChargingUi.fillWidth());
        LinearLayout doipGrid = ui.row();
        doipGrid.setGravity(Gravity.NO_GRAVITY);
        TextView[] col1 = doipTile(doipGrid, "CELL SOC SPREAD", false);
        doipVal1 = col1[0]; doipNote1 = col1[1];
        TextView[] col2 = doipTile(doipGrid, "AGED CAPACITY", true);
        doipVal2 = col2[0]; doipNote2 = col2[1];
        TextView[] col3 = doipTile(doipGrid, "12 V HEALTH", true);
        doipVal3 = col3[0]; doipNote3 = col3[1];
        TextView[] col4 = doipTile(doipGrid, "CHARGER & COOLANT", true);
        doipVal4 = col4[0]; doipNote4 = col4[1];
        doipPanel.addView(doipGrid, margins(ChargingUi.fillWidth(), 16));
        doipPanel.setVisibility(View.GONE);
        doipCard = doipPanel;

        // Optional TCAM checkup snapshot card: shown only when fresh TCAM checkup metrics exist and DoIP card is absent;
        // stays View.GONE on non-TCAM vehicles so their original layout is completely untouched.
        LinearLayout tcamPanel = ui.column();
        tcamPanel.setPadding(ui.dp(26), ui.dp(22), ui.dp(26), ui.dp(22));
        ui.panel(tcamPanel);
        LinearLayout tcamHead = ui.row();
        TextView tcamTitle = ui.label(21);
        ChargingUi.set(tcamTitle, "TCAM CHECKUP SNAPSHOT");
        tcamHead.addView(tcamTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tcamMeta = ui.text(19, ui.muted, 400);
        tcamHead.addView(tcamMeta, ChargingUi.wrap());
        tcamPanel.addView(tcamHead, ChargingUi.fillWidth());
        tcamGrid = ui.row();
        tcamGrid.setGravity(Gravity.NO_GRAVITY);
        tcamPanel.addView(tcamGrid, margins(ChargingUi.fillWidth(), 16));
        tcamCodeRule = ui.divider(false);
        ((LinearLayout.LayoutParams) tcamCodeRule.getLayoutParams()).topMargin = ui.dp(14);
        tcamPanel.addView(tcamCodeRule);
        LinearLayout codeRow = ui.row();
        TextView codeLabel = ui.label(18);
        ChargingUi.set(codeLabel, "BATTERY TRACEABILITY CODE");
        codeRow.addView(codeLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tcamCodeVal = ui.oneLine(ui.text(20, ui.text, 500));
        codeRow.addView(tcamCodeVal, ChargingUi.wrap());
        tcamPanel.addView(codeRow, margins(ChargingUi.fillWidth(), 12));
        tcamCodeRow = codeRow;
        tcamPanel.setVisibility(View.GONE);
        tcamCard = tcamPanel;

        LinearLayout rightCol = ui.column();
        rightCol.addView(right, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        rightCol.addView(doipPanel, margins(ChargingUi.fillWidth(), 18));
        rightCol.addView(tcamPanel, margins(ChargingUi.fillWidth(), 18));
        simpleRow.addView(rightCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.4f));
        simple = simpleRow;
        body.addView(simpleRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Expert: three trend charts over the latest readings
        LinearLayout expertCol = ui.column();
        LinearLayout charts = ui.row();
        charts.setGravity(Gravity.NO_GRAVITY);
        byTime = new HealthChartView(context, ui, "SOH vs date", "", 365.2425, "%/year", "");
        byKm = new HealthChartView(context, ui, "SOH vs distance", "", 10_000, "%/10k km", "");
        byDiff = new HealthChartView(context, ui, "SOH vs cell spread", "V diff", 1, "%/mV", "correlation, not cause");
        // the BMS's usable window (CAN, once per park): a finer capacity trend than the 0.5 % SOH steps
        byUsable = new HealthChartView(context, ui, "Usable energy vs date", "", 365.2425, "kWh/year", "");
        byUsable.setYUnit(" kWh");
        HealthChartView[] all = { byTime, byKm, byDiff, byUsable };
        for (int i = 0; i < all.length; i++) {
            if (i > 0) charts.addView(ui.space(20, 1));
            ui.panel(all[i]);
            charts.addView(all[i], ChargingUi.weight(1));
        }
        expertCol.addView(charts, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.25f));
        table = ui.column();
        table.setPadding(ui.dp(24), ui.dp(14), ui.dp(24), ui.dp(14));
        ui.panel(table);
        LinearLayout.LayoutParams tableLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        tableLp.topMargin = ui.dp(20);
        expertCol.addView(table, tableLp);
        expert = expertCol;
        body.addView(expertCol, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        showExpert("expert".equals(prefs.getString(PREF_VIEW, "simple")));
    }

    void updateKeepAliveNotice() { ChargingUi.syncBgOffNotice(bgNotice); }

    void setVisibleNow(boolean visible) {
        this.visible = visible;
        if (visible) updateKeepAliveNotice();
    }

    /** Refreshes the Health page once a background open-time or manual DoIP checkup completes. */
    void refreshIfDoipUpdated(DoipSnapshot latest) {
        if (visible && latest != null && latest.timestampMs > 0 && latest.timestampMs != lastDoipTs) refresh();
    }

    /** Refreshes the Health page when TCAM records a new SOH entry while the page is open. */
    void refreshIfSohUpdated(int count) {
        if (visible && count != lastSohCount) refresh();
    }

    /** Refreshes the TCAM checkup snapshot card when a newer TCAM sample arrives while the page is open. */
    void refreshIfTcamUpdated(TcamSnapshot latest) {
        long ts = latest == null ? 0L : latest.timestampMs;
        if (visible && ts != lastTcamTs) {
            renderTcam(latest, lastDoipTs > 0);
            long now = System.currentTimeMillis();
            double bmsPwr = PackEnergy.sohPowerPct(now);
            double sohPower = Double.isFinite(bmsPwr) ? bmsPwr : (latest != null ? latest.sohPowerPct : Double.NaN);
            double bmsCycles = PackEnergy.equivCycles(PackEnergy.totDchaCapAh(now), PackEnergy.totChrgCapAh(now), VehicleProfile.capacityAh());
            double cycles = Double.isFinite(bmsCycles) ? bmsCycles : (latest != null ? latest.equivCycles() : Double.NaN);
            renderSohAux(sohPower, cycles);
        }
    }

    /** Reads soh.csv off the UI thread; called when the page is shown (SOH changes at most once a day). */
    void refresh() {
        ChargingUi.background(() -> {
            try {
                long now = System.currentTimeMillis();
                List<SohRecorder.Entry> rows = BatteryDataHub.sohEntries();
                HealthModel model = HealthModel.from(rows, now, TimeZone.getDefault());
                List<PackEnergy.Entry> usable = BatteryDataHub.usableEntries();
                DoipSnapshot doip = BatteryDataHub.latestDoip();
                TcamSnapshot tcam = TcamChannel.latestFresh();
                double bmsPwr = PackEnergy.sohPowerPct(now);
                double sohPower = Double.isFinite(bmsPwr) ? bmsPwr : (tcam != null ? tcam.sohPowerPct : Double.NaN);
                double bmsCycles = PackEnergy.equivCycles(PackEnergy.totDchaCapAh(now), PackEnergy.totChrgCapAh(now), VehicleProfile.capacityAh());
                double cycles = Double.isFinite(bmsCycles) ? bmsCycles : (tcam != null ? tcam.equivCycles() : Double.NaN);
                final int count = rows.size();
                main.post(() -> {
                    lastSohCount = count;
                    if (visible) {
                        render(model);
                        renderSohAux(sohPower, cycles);
                        renderUsable(usable);
                        renderDoip(doip);
                        renderTcam(tcam, doip != null && doip.hasDeepHealthMetrics());
                    }
                });
            } catch (RuntimeException e) {
                Log.e(TAG, "Health page load failed", e);
            }
        });
    }

    private void renderSohAux(double sohPowerPct, double equivCycles) {
        StringBuilder sb = new StringBuilder();
        if (Double.isFinite(sohPowerPct) && sohPowerPct > 0 && sohPowerPct <= 100) {
            sb.append(I18n.f("SOH-P Power fade %s", UiFormat.fixed(sohPowerPct, 1, " %")));
        }
        if (Double.isFinite(equivCycles) && equivCycles > 0) {
            if (sb.length() > 0) sb.append("  \u00b7  ");
            sb.append(I18n.f("%d cycles", (int) Math.round(equivCycles)));
        }
        if (sb.length() == 0) {
            sohAux.setVisibility(View.GONE);
        } else {
            sohAux.setVisibility(View.VISIBLE);
            ChargingUi.set(sohAux, sb.toString());
        }
    }

    private void render(HealthModel m) {
        ring.setPct(m.latest);
        ChargingUi.set(soh, m.sohText);
        ChargingUi.set(verdict, m.verdict);
        verdict.setTextColor(m.latest >= 90 ? ui.good : m.latest >= 80 ? ui.warn : Double.isNaN(m.latest) ? ui.muted : ui.danger);
        ChargingUi.set(meta, m.source.isEmpty() ? I18n.t("No reading yet") : m.source + " · " + m.readAt + " · " + m.kmText);
        rates.setVisibility(m.enough ? View.VISIBLE : View.GONE);
        collect.setVisibility(m.enough ? View.GONE : View.VISIBLE);
        ChargingUi.set(rateKm, m.per10kText);
        ChargingUi.set(rateYear, m.perYearText);
        ChargingUi.set(projection, m.projection.isEmpty() ? "No drop yet" : m.projection);
        boolean hasReadings = Double.isFinite(m.latest);
        ChargingUi.set(collectHead, hasReadings ? m.collecting : UiFormat.MISSING);
        collectTrack.setVisibility(hasReadings ? View.VISIBLE : View.GONE);
        collectMilestones.setVisibility(hasReadings ? View.VISIBLE : View.GONE);
        if (hasReadings) {
            int[] thresholds = { 1, HealthModel.MIN_DAYS / 2, HealthModel.MIN_DAYS };
            for (int i = 0; i < milestoneBoxes.length; i++) {
                boolean reached = m.collectDays >= thresholds[i];
                milestoneBoxes[i].setBackground(ui.box(
                        reached ? (ui.night ? 0x1A85DAA4 : 0x14178657) : (ui.night ? 0x084CC9F0 : ui.surface),
                        reached ? (ui.night ? 0x5985DAA4 : 0x4D178657) : ui.panelEdge, 14));
                milestoneHeads[i].setTextColor(reached ? ui.good : ui.muted);
            }
        }
        sinceKicker.setVisibility(hasReadings ? View.VISIBLE : View.GONE);
        sinceRule.setVisibility(hasReadings ? View.VISIBLE : View.GONE);
        sinceNew.setVisibility(hasReadings ? View.VISIBLE : View.GONE);
        ui.track(collectTrack, 0, 100.0 * m.collectDays / HealthModel.MIN_DAYS);
        ChargingUi.set(sinceNew, m.sinceNew.isEmpty() ? UiFormat.MISSING : m.sinceNew);

        String d0 = m.table.isEmpty() ? "" : m.table.get(m.table.size() - 1)[0].split(" ")[0] + " " + m.table.get(m.table.size() - 1)[0].split(" ")[1];
        String d1 = m.table.isEmpty() ? "" : m.table.get(0)[0].split(" ")[0] + " " + m.table.get(0)[0].split(" ")[1];
        byTime.setNote(hasReadings ? m.roughNote : "");
        byKm.setNote(hasReadings ? m.roughNote : "");
        byTime.setData(m.days, m.pctsAll, m.byTime, d0, d1);
        byKm.setData(m.kms, m.pctsKm, m.byKm, kmLabel(m.kms, true), kmLabel(m.kms, false));
        byDiff.setData(m.diffs, m.pctsDiff, m.byDiff, mvLabel(m.diffs, true), mvLabel(m.diffs, false));

        table.removeAllViews();
        table.addView(tableRow(new String[]{"Date", "SOH", "Source", "Odometer", "V diff"}, true));
        for (int i = 0; i < Math.min(TABLE_ROWS, m.table.size()); i++) {
            table.addView(ui.divider(false));
            table.addView(tableRow(m.table.get(i), false));
        }
        if (m.table.isEmpty()) {
            TextView none = ui.text(22, ui.muted, 400);
            ChargingUi.set(none, VehicleProfile.becmSohReadable() ? "No SOH reading yet: open the app once in Park."
                    : "No battery health reading has been reported yet.");
            table.addView(none, margins(ChargingUi.fillWidth(), 16));
        }
    }

    /** Usable window (kWh) by day since the first park reading, with its trend; the latest value under the SOH. */
    private void renderUsable(List<PackEnergy.Entry> rows) {
        int n = rows.size();
        double[] x = new double[n], y = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = (rows.get(i).ts - rows.get(0).ts) / 86_400_000d;
            y[i] = rows.get(i).usableWh / 1000d;
        }
        TimeZone zone = TimeZone.getDefault();
        // like the SOH charts: a trend only once the readings span HealthModel.MIN_DAYS; and only through readings taken
        // at a mild pack temperature (or before temperatures were kept), since the window shrinks in the cold
        double[][] mild = HealthModel.mildOnly(rows, x, y);
        boolean enough = mild[0].length >= 2 && mild[0][mild[0].length - 1] - mild[0][0] >= HealthModel.MIN_DAYS;
        byUsable.setNote(n == 0 ? "" : enough ? I18n.t("trend from readings at 15-35 °C pack temperature")
                : I18n.f("rough until %d days of readings (%d so far)", HealthModel.MIN_DAYS, (int) x[n - 1] + 1));
        byUsable.setData(x, y, enough ? HealthModel.fit(mild[0], mild[1]) : null,
                n == 0 ? "" : UiFormat.date(rows.get(0).ts, zone), n == 0 ? "" : UiFormat.date(rows.get(n - 1).ts, zone));
        int live = VehicleProfile.usableWh();
        if (live > 0) ChargingUi.set(meta, meta.getText() + " · " + I18n.f("Usable %s (BMS)", UiFormat.fixed(live / 1000d, 1, " kWh")));
    }

    private void updateKicker(Context context) {
        boolean becm = BatteryDataHub.isDoipActiveForVehicle();
        boolean tcam = !becm && TcamChannel.isActive();
        ChargingUi.set(kicker, becm ? "DoIP SOH & deep checkup on open in Park · tap to read now"
                : tcam ? "TCAM SSH SOH readings are recorded automatically when available."
                : "BMS health readings are recorded when available in Park.");
        if (becm) {
            kicker.setOnClickListener(v -> {
                BatteryDataHub.readBecmSohNow();
                android.widget.Toast.makeText(context, I18n.t("Reading the BECM (Park only)…"), android.widget.Toast.LENGTH_SHORT).show();
            });
        } else {
            kicker.setOnClickListener(null);
            kicker.setClickable(false);
        }
    }

    private void renderDoip(DoipSnapshot d) {
        updateKicker(getContext());
        if (d == null || !d.hasDeepHealthMetrics()) {
            lastDoipTs = 0L;
            doipCard.setVisibility(View.GONE);
            return;
        }
        lastDoipTs = d.timestampMs;
        doipCard.setVisibility(View.VISIBLE);
        String timeText = d.timestampMs > 0 ? UiFormat.date(d.timestampMs, TimeZone.getDefault()) : "";
        ChargingUi.set(doipMeta, timeText.isEmpty() ? I18n.f("%d DIDs", d.respondedCount)
                : timeText + " \u00b7 " + I18n.f("%d DIDs", d.respondedCount));

        double spread = d.cellSocSpreadPct();
        ChargingUi.set(doipVal1, Double.isFinite(spread) ? UiFormat.fixed(spread, 2, " %") : UiFormat.MISSING);
        ChargingUi.set(doipNote1, Double.isFinite(d.cellSocMinPct) && Double.isFinite(d.cellSocMaxPct)
                ? UiFormat.fixed(d.cellSocMinPct, 1, "") + "\u2013" + UiFormat.fixed(d.cellSocMaxPct, 1, " %") : UiFormat.MISSING);

        double cap = Double.isFinite(d.estCapacityAh) ? d.estCapacityAh : d.estCapacity2Ah;
        ChargingUi.set(doipVal2, Double.isFinite(cap) ? UiFormat.fixed(cap, 1, " Ah") : UiFormat.MISSING);
        ChargingUi.set(doipNote2, Double.isFinite(d.dischargeLimitKw)
                ? I18n.f("Max out %.0f kW", d.dischargeLimitKw) : UiFormat.MISSING);

        String lvMain = Double.isFinite(d.lvTempC) ? UiFormat.fixed(d.lvTempC, 1, " \u00b0C") : UiFormat.MISSING;
        if (d.lvServiceDays >= 0) lvMain = Double.isFinite(d.lvTempC)
                ? UiFormat.fixed(d.lvTempC, 1, "\u00b0") + " \u00b7 " + I18n.f("%d d", d.lvServiceDays)
                : I18n.f("%d d", d.lvServiceDays);
        ChargingUi.set(doipVal3, lvMain);
        String lvSub = Double.isFinite(d.lvQuiescentMa) ? I18n.f("Idle %.0f mA", d.lvQuiescentMa) : "";
        if (Double.isFinite(d.lvCapacityAh)) lvSub = lvSub.isEmpty()
                ? UiFormat.fixed(d.lvCapacityAh, 0, " Ah") : lvSub + " \u00b7 " + UiFormat.fixed(d.lvCapacityAh, 0, " Ah");
        ChargingUi.set(doipNote3, lvSub.isEmpty() ? UiFormat.MISSING : lvSub);

        String chgMain = Double.isFinite(d.dcdcPcbTempC) && Double.isFinite(d.obcTempC)
                ? "DC " + UiFormat.fixed(d.dcdcPcbTempC, 0, "\u00b0") + " \u00b7 OBC " + UiFormat.fixed(d.obcTempC, 0, "\u00b0")
                : Double.isFinite(d.hvCoolantTempHiResC) ? UiFormat.fixed(d.hvCoolantTempHiResC, 1, " \u00b0C") : UiFormat.MISSING;
        ChargingUi.set(doipVal4, chgMain);
        String coolPart = Double.isFinite(d.hvCoolantTempHiResC) ? I18n.f("Coolant %.1f°", d.hvCoolantTempHiResC) : "";
        String ambPart = Double.isFinite(d.ambientTempC) ? I18n.f("Amb %.1f°", d.ambientTempC) : "";
        String chgSub = !coolPart.isEmpty() && !ambPart.isEmpty() ? coolPart + " \u00b7 " + ambPart
                : !coolPart.isEmpty() ? coolPart : !ambPart.isEmpty() ? ambPart : UiFormat.MISSING;
        ChargingUi.set(doipNote4, chgSub);
    }

    private void renderTcam(TcamSnapshot t, boolean doipShown) {
        if (doipShown || !TcamChannel.isActive() || t == null || !t.hasCheckupMetrics()) {
            lastTcamTs = 0L;
            tcamCard.setVisibility(View.GONE);
            return;
        }
        lastTcamTs = t.timestampMs;
        tcamCard.setVisibility(View.VISIBLE);

        StringBuilder metaParts = new StringBuilder();
        if (t.cellCount() > 0) metaParts.append(I18n.f("%d cells", t.cellCount()));
        if (t.tempSensorCount() > 0) {
            if (metaParts.length() > 0) metaParts.append(" \u00b7 ");
            metaParts.append(I18n.f("%d sensors", t.tempSensorCount()));
        }
        ChargingUi.set(tcamMeta, metaParts.length() > 0 ? metaParts.toString() : I18n.t("TCAM SSH"));

        tcamGrid.removeAllViews();
        int cols = 0;

        // 1) Power fade (SOH-P) & cell balancing / equivalent cycles
        if (Double.isFinite(t.sohPowerPct)) {
            double cyc = t.equivCycles();
            String balNote = t.hvBattBalFlg >= 0
                    ? I18n.t(t.hvBattBalFlg > 0 ? "Balancing active" : "Balancing idle")
                    : Double.isFinite(cyc) ? I18n.f("%d cycles", (int) Math.round(cyc)) : "SOH-P";
            cols = addTcamTile(cols, "POWER FADE", UiFormat.fixed(t.sohPowerPct, 1, " %"), balNote);
        } else if (Double.isFinite(t.equivCycles())) {
            String note = t.hvBattBalFlg >= 0
                    ? I18n.t(t.hvBattBalFlg > 0 ? "Balancing active" : "Balancing idle")
                    : I18n.t("BMS throughput");
            cols = addTcamTile(cols, "EQUIV CYCLES", I18n.f("%d cycles", (int) Math.round(t.equivCycles())), note);
        } else if (t.hvBattBalFlg >= 0) {
            cols = addTcamTile(cols, "CELL BALANCING", I18n.t(t.hvBattBalFlg > 0 ? "Balancing active" : "Balancing idle"), "HvBattBalFlg");
        }

        // 2) HV insulation resistance
        if (Double.isFinite(t.hvIsoRKohm)) {
            String isoNote = Double.isFinite(t.dcBusVoltageV)
                    ? I18n.f("Bus %.1f V", t.dcBusVoltageV)
                    : I18n.t(t.hvIsoRKohm >= 500 ? "Insulation normal" : "Insulation low");
            cols = addTcamTile(cols, "HV INSULATION", UiFormat.fixed(t.hvIsoRKohm, 0, " k\u03a9"), isoNote);
        }

        // 3) HV battery coolant inlet / outlet
        if (Double.isFinite(t.hvCoolantInC) || Double.isFinite(t.hvCoolantOutC)) {
            String val, note;
            if (Double.isFinite(t.hvCoolantInC) && Double.isFinite(t.hvCoolantOutC)) {
                val = UiFormat.fixed(t.hvCoolantInC, 1, "") + " / " + UiFormat.fixed(t.hvCoolantOutC, 1, " \u00b0C");
                note = I18n.f("In / Out \u00b7 \u0394 %.1f\u00b0", Math.abs(t.hvCoolantInC - t.hvCoolantOutC));
            } else if (Double.isFinite(t.hvCoolantInC)) {
                val = UiFormat.fixed(t.hvCoolantInC, 1, " \u00b0C");
                note = I18n.t("Inlet");
            } else {
                val = UiFormat.fixed(t.hvCoolantOutC, 1, " \u00b0C");
                note = I18n.t("Outlet");
            }
            cols = addTcamTile(cols, "COOLANT LOOP", val, note);
        }

        // 4) 12 V battery health (resistance / service days / capacity / relative capacity)
        if (Double.isFinite(t.lvResistanceMohm) || t.lvServiceDays >= 0
                || Double.isFinite(t.lvCapacityAh) || Double.isFinite(t.lvRelCapacityCn)) {
            String primary;
            StringBuilder sub = new StringBuilder();
            if (Double.isFinite(t.lvResistanceMohm)) {
                primary = UiFormat.fixed(t.lvResistanceMohm, 1, " m\u03a9");
                if (t.lvServiceDays >= 0) appendDot(sub, I18n.f("%d d", t.lvServiceDays));
                if (Double.isFinite(t.lvCapacityAh)) appendDot(sub, UiFormat.fixed(t.lvCapacityAh, 0, " Ah"));
                else if (Double.isFinite(t.lvRelCapacityCn)) appendDot(sub, UiFormat.fixed(t.lvRelCapacityCn * 100d, 0, " %"));
            } else if (t.lvServiceDays >= 0) {
                primary = I18n.f("%d d", t.lvServiceDays);
                if (Double.isFinite(t.lvCapacityAh)) appendDot(sub, UiFormat.fixed(t.lvCapacityAh, 0, " Ah"));
                if (Double.isFinite(t.lvRelCapacityCn)) appendDot(sub, UiFormat.fixed(t.lvRelCapacityCn * 100d, 0, " %"));
            } else if (Double.isFinite(t.lvCapacityAh)) {
                primary = UiFormat.fixed(t.lvCapacityAh, 0, " Ah");
                if (Double.isFinite(t.lvRelCapacityCn)) appendDot(sub, UiFormat.fixed(t.lvRelCapacityCn * 100d, 0, " %"));
            } else {
                primary = UiFormat.fixed(t.lvRelCapacityCn * 100d, 0, " %");
            }
            cols = addTcamTile(cols, "12 V HEALTH", primary, sub.length() > 0 ? sub.toString() : UiFormat.MISSING);
        }

        tcamGrid.setVisibility(cols > 0 ? View.VISIBLE : View.GONE);

        boolean hasCode = !t.batteryCode.isEmpty();
        tcamCodeRule.setVisibility(hasCode && cols > 0 ? View.VISIBLE : View.GONE);
        tcamCodeRow.setVisibility(hasCode ? View.VISIBLE : View.GONE);
        if (hasCode) ChargingUi.set(tcamCodeVal, t.batteryCode);
    }

    private int addTcamTile(int existingCols, String label, String value, String note) {
        TextView[] tv = doipTile(tcamGrid, label, existingCols > 0);
        ChargingUi.set(tv[0], value);
        ChargingUi.set(tv[1], note);
        return existingCols + 1;
    }

    private static void appendDot(StringBuilder sb, String part) {
        if (part == null || part.isEmpty()) return;
        if (sb.length() > 0) sb.append(" \u00b7 ");
        sb.append(part);
    }

    private TextView[] doipTile(LinearLayout row, String label, boolean gap) {
        if (gap) row.addView(ui.space(20, 1));
        LinearLayout col = ui.column();
        TextView k = ui.label(19);
        ChargingUi.set(k, label);
        col.addView(k);
        TextView v = ui.oneLine(ui.text(32, ui.text, 700));
        col.addView(v, margins(ChargingUi.fillWidth(), 6));
        TextView n = ui.oneLine(ui.text(20, ui.muted, 400));
        col.addView(n, margins(ChargingUi.fillWidth(), 4));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return new TextView[] { v, n };
    }

    private LinearLayout tableRow(String[] cells, boolean header) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(header ? 44 : 50));
        float[] weights = { 1.3f, 1f, 1f, 1.1f, 0.9f };
        for (int i = 0; i < cells.length; i++) {
            TextView t;
            if (!header && i == 2) {
                boolean highlight = HealthModel.sourceName(SohRecorder.BECM).equals(cells[i])
                        || HealthModel.sourceName(SohRecorder.TCAM).equals(cells[i]);
                t = ui.tag(cells[i], highlight, false);
                t.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
                LinearLayout holder = ui.row();
                holder.addView(t, ChargingUi.wrap());
                row.addView(holder, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights[i]));
                continue;
            }
            t = ui.oneLine(header ? ui.label(20) : ui.text(23, ui.text, i == 1 ? 700 : 400));
            ChargingUi.set(t, cells[i]);
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights[i]));
        }
        return row;
    }

    private TextView tile(LinearLayout column, String label) {
        LinearLayout tile = ui.column();
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(ui.dp(32), ui.dp(20), ui.dp(32), ui.dp(20));
        ui.panel(tile);
        TextView k = ui.label(22);
        ChargingUi.set(k, label);
        tile.addView(k);
        TextView value = ui.text(40, ui.text, 650);
        tile.addView(value, margins(ChargingUi.fillWidth(), 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        if (column.getChildCount() > 0) lp.topMargin = ui.dp(20);
        column.addView(tile, lp);
        return value;
    }

    private TextView toggle(String label) {
        TextView t = ui.text(24, ui.muted, 650);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(ui.dp(60));
        t.setPadding(ui.dp(28), 0, ui.dp(28), 0);
        ChargingUi.set(t, label);
        t.setClickable(true);
        return t;
    }

    void showView(String view) { showExpert("expert".equals(view)); }

    private void showExpert(boolean on) {
        expertShown = on;
        simple.setVisibility(on ? View.GONE : View.VISIBLE);
        expert.setVisibility(on ? View.VISIBLE : View.GONE);
        ui.pill(simpleTab, !on, 999);
        ui.pill(expertTab, on, 999);
        prefs.edit().putString(PREF_VIEW, on ? "expert" : "simple").apply();
    }

    private static String kmLabel(double[] kms, boolean low) {
        if (kms.length == 0) return "";
        double v = low ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
        for (double k : kms) v = low ? Math.min(v, k) : Math.max(v, k);
        return String.format(java.util.Locale.US, "%,.0f km", v);
    }

    private static String mvLabel(double[] mv, boolean low) {
        if (mv.length == 0) return "";
        double v = low ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
        for (double k : mv) v = low ? Math.min(v, k) : Math.max(v, k);
        return UiFormat.fixed(v, 0, " mV");
    }

    private LinearLayout.LayoutParams margins(LinearLayout.LayoutParams lp, int topDp) {
        lp.topMargin = ui.dp(topDp);
        return lp;
    }
}
