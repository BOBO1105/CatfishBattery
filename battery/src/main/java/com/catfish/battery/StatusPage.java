package com.catfish.battery;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONObject;

/**
 * Status page: the Pack card (title, live badge, Schematic/Cells switch, cell over sensor counters, two-tap
 * Reset totals), the schematic with its energy-flow overlay or the Cells view, the legend, and the facts rows with the
 * energy totals. Native port of the WebView status page (BatteryWebPages renderBattery / batteryScript). The SOH badge
 * left the header: SOH is drawn in the schematic's HV PACK block (backlog 2).
 */
final class StatusPage extends FrameLayout {
    private static final String TAG = "CatfishBattery";
    private static final String PREFS = "status_page", PREF_VIEW = "packView";
    /** The WebView's caption (hidden on the car window: BatteryWindowStyle set .packCaption display:none); kept for a11y. */
    static final String CAPTION = "Positions are illustrative: the vehicle does not report where a cell or sensor sits. "
            + "Colours are the distance from the pack median. Loads are HvCabinThermPwrCns, HvBattThermPwrCns and "
            + "HvConvPwrAct; Motor is IsgUDc \u00d7 IsgIDc; Other is the balance. Capacity: nominal is cells \u00d7 Ah \u00d7 3.2 V, "
            + "usable is the BMS's energy left plus room to full, remaining is the BMS's energy left. Health is "
            + "the BMS state of health (HvBattEgyCdn, 0.5 % steps; it matched the BECM's dealer SOH), saved once each time "
            + "the car is parked, and shown in the HV PACK block.";

    private final StatusStyle s;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final StatusFreshness freshness = new StatusFreshness();
    private final SharedPreferences prefs;

    private final TextView liveBadge, tabSchematic, tabCells, cellCount, sensorCount;
    private final TextView cellMax, cellMin, cellDelta, tMax, tMin, tSpread;
    private final TextView[] factTitles = new TextView[6];
    private final TextView capNominal, capUsable, capRemaining, capNominalNote, capUsableNote, capRemainingNote;
    private final CapacityBattery capacityBattery;
    private final TextView cellMaxNote, cellMinNote, cellDeltaNote, tMaxNote, tMinNote, tSpreadNote;
    private final TextView legendCells, legendSensors;
    private final View cellsSwatches, sensorsSwatches;
    private final View packWrap, legend, schematicPanel;
    private View capLegend;
    private final PackSchematicView schematic;
    private final FlowOverlayView flow;
    private final CellsView cells;

    private boolean visible, cellsShown;
    private int liveColor;
    private JSONObject lastData, history;
    private long historyAt;

    StatusPage(Context context) {
        super(context);
        s = new StatusStyle(context);
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(s.card());
        card.setPadding(s.px(28), s.px(24), s.px(28), s.px(24));
        addView(card, match());

        // header: title on the left, the actions on the right
        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setMinimumHeight(s.px(76));
        LinearLayout titles = new LinearLayout(context);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = s.night ? s.text(context, 34, 500, s.text) : s.text(context, 32, 700, s.text);
        title.setText(R.string.status_pack_title);
        titles.addView(title);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        // no "Reset totals" here any more: the totals left this page (2026-12-01); Settings > Totals & reset keeps it
        liveBadge = badge(context, s.good);
        LinearLayout tabs = new LinearLayout(context);
        tabs.setPadding(s.px(6), s.px(6), s.px(6), s.px(6));
        tabs.setBackground(s.night ? s.round(0, 999, StatusStyle.alpha(s.accent, 0.18f), 1) : s.round(s.bgDeep, 20, s.line, 1));
        tabSchematic = tab(context, I18n.t("Schematic"));
        tabCells = tab(context, I18n.t("Cells"));
        tabs.addView(tabSchematic);
        tabs.addView(tabCells, margins(wrap(), s.px(23), 0, 0, 0));
        tabSchematic.setOnClickListener(v -> showCells(false, true));
        tabCells.setOnClickListener(v -> showCells(true, true));
        // no cell voltages or sensor temperatures on this car: no Cells view, so no switch either
        if (!VehicleProfile.showsCellsView()) tabs.setVisibility(GONE);
        cellCount = badge(context, s.accent);
        sensorCount = badge(context, s.accent);
        cellCount.setContentDescription(I18n.t("Cell voltages collected"));
        sensorCount.setContentDescription(I18n.t("Temperature sensors seen"));
        // cells over sensors, right-aligned, compact so the stack stays within the header height
        LinearLayout counts = new LinearLayout(context);
        counts.setOrientation(LinearLayout.VERTICAL);
        counts.setGravity(Gravity.END);
        for (TextView count : new TextView[]{ cellCount, sensorCount }) {
            count.setMinHeight(s.px(36));
            count.setPadding(s.px(16), s.px(3), s.px(16), s.px(3));
        }
        counts.addView(cellCount, wrap());
        counts.addView(sensorCount, margins(wrap(), 0, s.px(6), 0, 0));
        View[] actions = { liveBadge, tabs, counts };
        for (int i = 0; i < actions.length; i++) head.addView(actions[i], margins(wrap(), i == 0 ? 0 : s.px(18), 0, 0, 0));
        card.addView(head, margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, 0, 0, s.px(20)));

        // body: the schematic (pack + flow overlay + legend) or the Cells view
        FrameLayout body = new FrameLayout(context);
        LinearLayout schem = new LinearLayout(context);
        schem.setOrientation(LinearLayout.VERTICAL);
        FrameLayout wrap = new FrameLayout(context);
        // no panel here: PackSchematicView paints its own themed panel; a second one drew a double frame
        wrap.setClipToOutline(true);
        wrap.setContentDescription(I18n.t(VehicleProfile.hasEx5PackDrawing() ? CAPTION : "Illustrative pack layout. Cell colours show deviation from the pack median."));
        // the flow dots must sit exactly over the drawing: both fill the same FrameLayout and share its 1180x470 mapping
        FrameLayout packBox = new FrameLayout(context);
        schematic = new PackSchematicView(context);
        flow = new FlowOverlayView(context);
        schematic.setNight(s.night);
        flow.setNight(s.night);
        packBox.addView(schematic, match());
        packBox.addView(flow, match());
        wrap.addView(packBox, match());
        schem.addView(wrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout leg = new LinearLayout(context);
        legendCells = s.text(context, 20, 600, s.muted);
        legendSensors = s.text(context, 20, 600, s.muted);
        legendCells.setMaxLines(1);
        legendCells.setEllipsize(TextUtils.TruncateAt.END);
        legendSensors.setMaxLines(1);
        legendSensors.setEllipsize(TextUtils.TruncateAt.END);
        // legend columns follow the facts groups below (3 : 3 : 4.5, 18 px gaps), so each scale sits over its group
        LinearLayout cellsSw = swatches(context, new String[] { "\u22642 mV", "\u22648 mV", ">8 mV" });
        LinearLayout sensorsSw = swatches(context, new String[] { "<35 \u00b0C", "35\u201342 \u00b0C", ">42 \u00b0C" });
        cellsSwatches = cellsSw;
        sensorsSwatches = sensorsSw;
        leg.addView(scaleRow(context, legendCells, cellsSw),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3));
        leg.addView(scaleRow(context, legendSensors, sensorsSw),
                margins(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3), s.px(18), 0, 0, 0));
        capLegend = capacityLegend(context);
        leg.addView(capLegend, margins(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 4.5f), s.px(18), 0, 0, 0));
        leg.setVisibility(VehicleProfile.showsPackSchematic() ? VISIBLE : GONE);
        schem.addView(leg, margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, s.px(14), 0, 0));
        cells = new CellsView(context);
        body.addView(schem, match());
        body.addView(cells, match());
        card.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        packWrap = wrap;
        legend = leg;
        schematicPanel = schem;

        // facts: cells, sensors, energy totals (3 : 3 : 4.5 like the window CSS)
        LinearLayout facts = new LinearLayout(context);
        facts.setBaselineAligned(false);
        LinearLayout cellGroup = group(context), tempGroup = group(context), capGroup = group(context);
        // every cell has a note line, so the six on the left line up with the four energy figures
        cellMaxNote = note(context, UiFormat.MISSING);
        cellMinNote = note(context, UiFormat.MISSING);
        cellDeltaNote = note(context, UiFormat.MISSING);
        tMaxNote = note(context, UiFormat.MISSING);
        tMinNote = note(context, UiFormat.MISSING);
        tSpreadNote = note(context, UiFormat.MISSING);
        cellMax = fact(context, cellGroup, I18n.t("Max"), cellMaxNote, 0);
        cellMin = fact(context, cellGroup, I18n.t("Min"), cellMinNote, 1);
        cellDelta = fact(context, cellGroup, I18n.t("Diff"), cellDeltaNote, 2);
        tMax = fact(context, tempGroup, I18n.t("T max"), tMaxNote, 3);
        tMin = fact(context, tempGroup, I18n.t("T min"), tMinNote, 4);
        tSpread = fact(context, tempGroup, I18n.t("Spread"), tSpreadNote, 5);
        // capacity: nominal, usable today, remaining, and a battery filled with them (replaces the used / charged / regen / cost totals)
        capNominalNote = note(context, UiFormat.MISSING);
        capUsableNote = note(context, UiFormat.MISSING);
        capRemainingNote = note(context, UiFormat.MISSING);
        capNominal = fact(context, capGroup, dotted(I18n.t(VehicleProfile.reportsPackCapacity() ? "Reported pack capacity" : "Nominal capacity"), lossColor()), capNominalNote);
        capUsable = fact(context, capGroup, dotted(I18n.t("Usable capacity"), usedColor()), capUsableNote);
        capRemaining = fact(context, capGroup, dotted(I18n.t("Remaining capacity"), s.accent), capRemainingNote);
        // a blue battery over the remaining cell, under the 12 V card's green one and the same size (owner, 2026-12-01:
        // nicer than the bar that ran along the bottom); the remaining cell is a little wider to hold it
        ((LinearLayout.LayoutParams) ((View) capRemaining.getParent()).getLayoutParams()).weight = 1.3f;
        capacityBattery = new CapacityBattery(context, s.accent, usedColor(), lossColor(), s.night ? 0x8C9AA7BD : s.muted,
                s.px(37), s.px(28));
        FrameLayout capBox = new FrameLayout(context);
        capBox.addView(capGroup, match());
        capBox.addView(capacityBattery, match());
        View.OnLayoutChangeListener align = (v, l, t, r, b, ol, ot, or, ob) -> main.post(this::alignCapacityBattery);
        schematic.addOnLayoutChangeListener(align);
        capacityBattery.addOnLayoutChangeListener(align);
        facts.addView(cellGroup, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3));
        facts.addView(tempGroup, margins(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3), s.px(18), 0, 0, 0));
        facts.addView(capBox, margins(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 4.5f), s.px(18), 0, 0, 0));
        card.addView(facts, margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, s.px(18), 0, 0));

        showCells("cells".equals(prefs.getString(PREF_VIEW, "schematic")), false);
        draw(new JSONObject());
    }

    /** Called about once a second while visible with BatteryDataHub.dataJson(). */
    void refresh(JSONObject batteryData) {
        if (batteryData == null) return;
        lastData = batteryData;
        draw(batteryData);
    }

    void setVisibleNow(boolean visible) {
        this.visible = visible;
        boolean run = visible && !cellsShown;
        flow.setRunning(run);
        schematic.setRunning(run);
    }

    @Override protected void onDetachedFromWindow() {
        flow.setRunning(false);
        schematic.setRunning(false);
        main.removeCallbacksAndMessages(null);
        io.shutdownNow();
        super.onDetachedFromWindow();
    }

    private void draw(JSONObject data) {
        StatusFreshness.State f = freshness.update(data.optBoolean("streamConnected", false),
                data.optLong("lastUpdatedMs", 0), System.currentTimeMillis());
        set(liveBadge, f.label);
        int live = f.kind == StatusFreshness.LIVE ? s.good : f.kind == StatusFreshness.STALE ? s.warn : s.night ? s.muted : s.danger;
        if (liveColor != live) {
            liveColor = live;
            liveBadge.setTextColor(live);
            liveBadge.setBackground(badgeBg(live, f.kind == StatusFreshness.OFFLINE && s.night));
            liveBadge.setCompoundDrawablesRelativeWithIntrinsicBounds(dot(live), null, null, null);
        }
        float alpha = f.dim ? 0.6f : 1f;
        packWrap.setAlpha(alpha);
        legend.setAlpha(alpha);
        cells.setAlpha(alpha);

        StatusFacts x = StatusFacts.from(data);
        if (x.hybridSummary) {
            set(cellCount, x.hyBadgeTop);
            set(sensorCount, x.hyBadgeBottom);
            for (int i = 0; i < 6; i++) set(factTitles[i], x.hyTitle[i]);
            set(cellMax, x.hyVal[0]);
            set(cellMin, x.hyVal[1]);
            set(cellDelta, x.hyVal[2]);
            cellDelta.setTextColor(s.text);
            set(tMax, x.hyVal[3]);
            set(tMin, x.hyVal[4]);
            tMax.setTextColor(s.text);
            tMin.setTextColor(s.text);
            set(tSpread, x.hyVal[5]);
            set(cellMaxNote, x.hyNote[0]);
            set(cellMinNote, x.hyNote[1]);
            set(cellDeltaNote, x.hyNote[2]);
            set(tMaxNote, x.hyNote[3]);
            set(tMinNote, x.hyNote[4]);
            set(tSpreadNote, x.hyNote[5]);
            cellsSwatches.setVisibility(View.GONE);
            sensorsSwatches.setVisibility(View.GONE);
            set(legendCells, x.hyLegendLeft);
            set(legendSensors, x.hyLegendMid);
        } else {
            set(cellCount, x.cellCount);
            set(sensorCount, x.sensorCount);
            set(factTitles[0], I18n.t("Max"));
            set(factTitles[1], I18n.t("Min"));
            set(factTitles[2], I18n.t("Diff"));
            set(factTitles[3], I18n.t("T max"));
            set(factTitles[4], I18n.t("T min"));
            set(factTitles[5], I18n.t("Spread"));
            set(cellMax, x.cellMax);
            set(cellMin, x.cellMin);
            set(cellDelta, x.cellDelta);
            cellDelta.setTextColor(level(x.cellDelta, x.deltaLevel));
            set(tMax, x.tempMax);
            set(tMin, x.tempMin);
            tMax.setTextColor(level(x.tempMax, x.tempMaxLevel));
            tMin.setTextColor(level(x.tempMin, x.tempMinLevel));
            set(tSpread, x.tempSpread);
            set(cellMaxNote, x.cellMaxNote);
            set(cellMinNote, x.cellMinNote);
            set(cellDeltaNote, x.cellDeltaNote);
            set(tMaxNote, x.tempMaxNote);
            set(tMinNote, x.tempMinNote);
            set(tSpreadNote, x.tempSpreadNote);
            cellsSwatches.setVisibility(View.VISIBLE);
            sensorsSwatches.setVisibility(View.VISIBLE);
            legendCells.setText(scaleText(I18n.t("Cells"), x.legendVmin, x.legendVmax));
            legendSensors.setText(scaleText(I18n.t("Sensors"), x.legendTmin, x.legendTmax));
        }
        set(capNominal, x.nominal);
        set(capUsable, x.usable);
        set(capRemaining, x.remaining);
        set(capNominalNote, x.nominalNote);
        set(capUsableNote, x.usableNote);
        set(capRemainingNote, x.remainingNote);
        capacityBattery.set(x.remainingShare, x.usedShare, x.lossShare);
        if (VehicleProfile.hidesUnavailableReadings()) {
            // what the car does not give (usable and remaining until measured on drives) is left out, the battery too
            boolean usable = !UiFormat.MISSING.equals(x.usable), remaining = !UiFormat.MISSING.equals(x.remaining);
            shown((View) capUsable.getParent(), usable);
            shown((View) capRemaining.getParent(), remaining);
            shown(capacityBattery, remaining);
            shown(capLegend, usable || remaining);
        }

        if (cellsShown) cells.setModel(CellsModel.from(data));
        else {
            long now = System.currentTimeMillis();
            if (now - historyAt > 30_000) loadHistory(now); // the sparkline's points: the log, read every 30 s
            schematic.setTrend(history == null ? null : SocTrend.of(history, data, now, TimeZone.getDefault()));
            schematic.setData(data);
            flow.setData(data);
        }
    }

    /**
     * Puts the capacity battery right under the 12 V battery of the drawing (same left edge and size, from the laid-out
     * schematic) and keeps the remaining cell's text clear of it. With the Cells view up it keeps the last place.
     */
    private void alignCapacityBattery() {
        if (schematic.getWidth() > 0 && schematic.isShown()) {
            android.graphics.RectF glyph = schematic.lvGlyphBounds();
            int[] a = new int[2], b = new int[2];
            schematic.getLocationInWindow(a);
            capacityBattery.getLocationInWindow(b);
            capacityBattery.place(a[0] + glyph.left - b[0], glyph.height());
        }
        if (capacityBattery.getWidth() == 0) return;
        View cell = (View) capRemaining.getParent();
        int pad = Math.max(s.px(20), Math.round(capacityBattery.getWidth() - capacityBattery.bodyLeft()) + s.px(16));
        if (cell.getPaddingRight() != pad) cell.setPadding(cell.getPaddingLeft(), cell.getPaddingTop(), pad, cell.getPaddingBottom());
    }

    private static void shown(View v, boolean on) {
        int want = on ? View.VISIBLE : View.GONE;
        if (v.getVisibility() != want) v.setVisibility(want);
    }

    /** Band colour of a reading; a missing one ("--") stays in the plain text colour, not green. */
    private int level(String shown, int l) {
        if (!VehicleProfile.hasLfpReference() || UiFormat.MISSING.equals(shown)) return s.text;
        return l == StatusFormat.DANGER ? s.danger : l == StatusFormat.WARN ? s.warn : s.good;
    }

    /** "cells" or "schematic", from the launch intent. */
    void showView(String view) { showCells("cells".equals(view), true); }

    private void showCells(boolean on, boolean save) {
        if (!VehicleProfile.showsCellsView()) on = false;
        cellsShown = on;
        schematicPanel.setVisibility(on ? View.GONE : View.VISIBLE);
        cells.setVisibility(on ? View.VISIBLE : View.GONE);
        styleTab(tabSchematic, !on);
        styleTab(tabCells, on);
        boolean run = visible && !on;
        flow.setRunning(run);
        schematic.setRunning(run);
        if (save) prefs.edit().putString(PREF_VIEW, on ? "cells" : "schematic").apply();
        if (lastData != null) draw(lastData);
    }

    private void loadHistory(long now) {
        historyAt = now;
        submit(() -> {
            JSONObject loaded = new JSONObject(BatteryDataHub.historyJson("24h"));
            main.post(() -> history = loaded);
        });
    }

    private interface Job { void run() throws Exception; }

    private void submit(Job job) {
        if (io.isShutdown()) return;
        io.execute(() -> {
            try { job.run(); } catch (Exception e) { Log.e(TAG, "Status page background job failed", e); }
        });
    }

    // --- view builders ---

    private static void set(TextView t, String text) {
        if (!TextUtils.equals(t.getText(), text)) t.setText(text);
    }

    private CharSequence scaleText(String name, String lo, String hi) {
        SpannableStringBuilder b = new SpannableStringBuilder(name + "  ");
        int start = b.length();
        b.append(lo).append(" \u2192 ").append(hi);
        b.setSpan(new ForegroundColorSpan(s.text), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }

    private LinearLayout swatches(Context c, String[] bands) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int[] colors = { s.good, s.warn, s.danger };
        for (int i = 0; i < bands.length; i++) {
            View sw = new View(c);
            sw.setBackground(s.round(colors[i], 2, 0, 0));
            row.addView(sw, margins(new LinearLayout.LayoutParams(s.px(16), s.px(12)), 0, 0, s.px(5), 0));
            TextView t = s.text(c, 19, 400, s.muted2);
            t.setText(bands[i]);
            row.addView(t, margins(wrap(), 0, 0, s.px(16), 0));
        }
        return row;
    }

    private View scaleRow(Context c, TextView label, View sw) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(label, margins(wrap(), 0, 0, s.px(14), 0));
        row.addView(sw, wrap());
        return row;
    }

    private TextView badge(Context c, int color) {
        TextView t = s.text(c, 21, s.night ? 600 : 700, color);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(s.px(48));
        t.setPadding(s.px(18), s.px(8), s.px(18), s.px(8));
        t.setCompoundDrawablePadding(s.px(8));
        t.setMaxLines(1);
        t.setBackground(badgeBg(color, false));
        return t;
    }

    /** Day: a tinted pill; night: an outline only. */
    private GradientDrawable badgeBg(int color, boolean quiet) {
        if (s.night) return s.round(0, 999, quiet ? 0x1FFFFFFF : StatusStyle.alpha(color, 0.35f), 1);
        return s.round(StatusStyle.alpha(color, 0.10f), 999, StatusStyle.alpha(color, 0.25f), 1);
    }

    private GradientDrawable dot(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setSize(s.px(10), s.px(10));
        return d;
    }

    private TextView tab(Context c, String text) {
        TextView t = s.text(c, 24, s.night ? 600 : 700, s.muted);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(s.px(76));
        t.setMinWidth(s.px(92));
        t.setPadding(s.px(26), s.px(12), s.px(26), s.px(12));
        t.setClickable(true);
        return t;
    }

    private void styleTab(TextView t, boolean active) {
        t.setSelected(active);
        t.setTextColor(active ? s.onAccent : s.muted);
        t.setBackground(pressable(s.round(active ? s.accent : 0, s.night ? 999 : 15, 0, 0)));
    }

    private RippleDrawable pressable(GradientDrawable shape) {
        return new RippleDrawable(ColorStateList.valueOf(StatusStyle.alpha(s.accent, 0.3f)), shape, null);
    }

    private LinearLayout group(Context c) {
        LinearLayout g = new LinearLayout(c);
        g.setBaselineAligned(false);
        g.setBackground(s.round(s.bgDeep, 18, s.line, 1));
        g.setClipToOutline(true);
        // a bare View divider with MATCH_PARENT height inside this wrap_content row measures to all the space left
        // and pushed the schematic to zero height; LinearLayout dividers take the row's real height instead
        android.graphics.drawable.GradientDrawable line = new android.graphics.drawable.GradientDrawable();
        line.setColor(s.lineSoft);
        line.setSize(Math.max(1, s.px(1)), 1);
        g.setDividerDrawable(line);
        g.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        return g;
    }

    private int usedColor() { return StatusStyle.alpha(s.accent, 0.38f); }

    private int lossColor() { return s.night ? 0x40FFFFFF : StatusStyle.alpha(s.muted, 0.45f); }

    /** "● label" with the dot in the bar colour it stands for. */
    private static CharSequence dotted(String label, int color) {
        android.text.SpannableString t = new android.text.SpannableString("\u25cf " + label);
        t.setSpan(new android.text.style.ForegroundColorSpan(color), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return t;
    }

    /** Over the capacity group, like the scales over the cells and sensors: what the battery's three fills are. */
    private View capacityLegend(Context c) {
        TextView t = s.text(c, 20, 600, s.muted);
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder(I18n.t("Capacity") + "  ");
        Object[][] parts = { { I18n.t("left"), s.accent }, { I18n.t("used"), usedColor() }, { I18n.t("ageing, reserve, cold"), lossColor() } };
        for (Object[] p : parts) {
            int at = b.length();
            b.append("\u25a0");
            b.setSpan(new android.text.style.ForegroundColorSpan((Integer) p[1]), at, at + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.append(" ").append((String) p[0]).append("   ");
        }
        t.setText(b);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** One facts cell: label, value, optional note; cells after the first get a soft divider on the left. */
    private TextView fact(Context c, LinearLayout group, CharSequence label, TextView note) {
        return fact(c, group, label, note, -1);
    }

    private TextView fact(Context c, LinearLayout group, CharSequence label, TextView note, int titleSlot) {
        LinearLayout cell = new LinearLayout(c);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(s.px(20), s.px(16), s.px(20), s.px(16));
        TextView l = s.text(c, 22, 600, s.muted);
        l.setText(label);
        l.setMaxLines(1);
        l.setEllipsize(TextUtils.TruncateAt.END);
        if (titleSlot >= 0 && titleSlot < factTitles.length) factTitles[titleSlot] = l;
        TextView v = s.text(c, 32, 700, s.text);
        v.setText(UiFormat.MISSING);
        v.setMaxLines(1);
        v.setEllipsize(TextUtils.TruncateAt.END);
        cell.addView(l);
        cell.addView(v, margins(wrap(), 0, s.px(6), 0, 0));
        if (note != null) cell.addView(note, margins(wrap(), 0, s.px(4), 0, 0));
        group.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    private TextView note(Context c, String text) {
        TextView t = s.text(c, 18, 400, s.muted2);
        t.setText(text);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams p, int l, int t, int r, int b) {
        p.setMargins(l, t, r, b);
        return p;
    }
}
