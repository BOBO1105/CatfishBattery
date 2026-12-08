package com.catfish.battery;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.TextPaint;
import android.view.View;

import java.util.List;

/**
 * The Status page's Cells view on one Canvas: the four modules (rows P1 P4 / P2 P3, the BMS strip at the front) with 30 or
 * 29 cell tiles each in 10 x 3 grids, then the 12 sensor tiles. Same bands, labels and ▼ / ▲ markers as the WebView Cells
 * view (BatteryWebPages drawPacks / drawSensorTiles); the numbers come from {@link CellsModel}.
 * Cell tiles move like the schematic's cells ({@link CellMotion}): green stays flat, a high cell lifts as a raised key
 * with a 3D edge and a shadow, a red one lifts fully and bobs with a glow, a low one sinks, and a reading that changes
 * anything sends a small wave across the grid from the most deviating cell.
 */
final class CellsView extends View {
    private final StatusStyle s;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG), value = new TextPaint(Paint.ANTI_ALIAS_FLAG),
            mark = new TextPaint(Paint.ANTI_ALIAS_FLAG), head = new TextPaint(Paint.ANTI_ALIAS_FLAG),
            small = new TextPaint(Paint.ANTI_ALIAS_FLAG), front = new TextPaint(Paint.ANTI_ALIAS_FLAG),
            chip = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final DashPathEffect dash;
    private final RectF r = new RectF(), r2 = new RectF(), tileBox = new RectF(), inset = new RectF();
    private CellsModel model;
    private final CellMotion motion = new CellMotion(VehicleProfile.MAX_CELLS, ValueAnimator.areAnimatorsEnabled(), true);
    private final float[] lifts = new float[VehicleProfile.MAX_CELLS];
    private final int[] liftColors = new int[VehicleProfile.MAX_CELLS];
    private final boolean[] dangers = new boolean[VehicleProfile.MAX_CELLS];
    private long now;

    CellsView(Context context) {
        super(context);
        s = new StatusStyle(context);
        stroke.setStyle(Paint.Style.STROKE);
        dash = new DashPathEffect(new float[] { s.px(5), s.px(4) }, 0);
        label.setTypeface(StatusStyle.weight(600));
        label.setFontFeatureSettings("tnum");
        value.setTypeface(StatusStyle.weight(700));
        value.setFontFeatureSettings("tnum");
        mark.setTypeface(StatusStyle.weight(700));
        mark.setTextAlign(Paint.Align.RIGHT);
        head.setTypeface(StatusStyle.weight(700));
        head.setFontFeatureSettings("tnum");
        small.setTypeface(StatusStyle.weight(400));
        small.setFontFeatureSettings("tnum");
        front.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        front.setTextAlign(Paint.Align.CENTER);
        front.setLetterSpacing(0.14f);
        chip.setTypeface(StatusStyle.weight(600));
        setContentDescription(I18n.t("Cell voltages in four modules and the temperature sensors"));
    }

    void setModel(CellsModel m) {
        model = m;
        int hot = 0;
        double worst = -1;
        for (CellsModel.Module mod : m.modules) {
            for (CellsModel.Tile t : mod.tiles) {
                int i = t.cell - 1;
                lifts[i] = CellMotion.lift(band(t.band), t.deviation);
                liftColors[i] = valueColor(t.band);
                dangers[i] = t.band == CellsModel.DANGER;
                if (Double.isFinite(t.deviation) && Math.abs(t.deviation) > worst) { worst = Math.abs(t.deviation); hot = i; }
            }
        }
        motion.retarget(lifts, liftColors, dangers, hot, SystemClock.uptimeMillis());
        invalidate();
    }

    private static SchematicReadings.Band band(int band) {
        return band == CellsModel.DANGER ? SchematicReadings.Band.DANGER : band == CellsModel.WARN ? SchematicReadings.Band.WARN
                : band == CellsModel.GOOD ? SchematicReadings.Band.GOOD : SchematicReadings.Band.WAIT;
    }

    private int valueColor(int band) {
        return band == CellsModel.WAIT ? s.muted2 : band == CellsModel.GOOD ? s.text : s.band(band);
    }

    /** Module tile grid {rows, cols}: keep 3 rows for <=36 cells (EX5 30/29 -> 3x10, 134s 34 -> 3x12), wrap denser packs (60 -> 5x12). */
    static int[] moduleGrid(int count) {
        if (count <= 36) return new int[] { 3, Math.max(10, (count + 2) / 3) };
        int rows = Math.max(3, Math.min(6, (count + 11) / 12));
        return new int[] { rows, (count + rows - 1) / rows };
    }

    /** Sensor strip grid {rows, cols}: keep 1 row for <=16 sensors (EX5 12 -> 1x12), wrap denser packs (33 -> 2x17). */
    static int[] sensorGrid(int count) {
        if (count <= 16) return new int[] { 1, Math.max(1, count) };
        int rows = count <= 36 ? 2 : 3;
        return new int[] { rows, (count + rows - 1) / rows };
    }

    @Override protected void onDraw(Canvas c) {
        if (model == null) return;
        now = SystemClock.uptimeMillis();
        motion.step(now);
        float w = getWidth(), h = getHeight();
        int[] sg = sensorGrid(model.sensors.size());
        int sRows = sg[0], sCols = sg[1];
        float headH = s.px(32), gap = s.px(8), rowGap = s.px(18);
        float tileH = sRows == 1 ? s.px(76) : s.px(56);
        float sGap = sRows == 1 ? gap : s.px(6);
        float sensorStripH = sRows * tileH + (sRows - 1) * sGap;
        float sensorTop = h - sensorStripH;
        float infoTop = sensorTop - gap - headH;
        float modsBottom = infoTop - s.px(12);

        if (!VehicleProfile.hasEx5PackDrawing() && model.modules.isEmpty()) {
            float maxTextW = Math.max(s.px(80), w - s.px(88));
            float textSz = s.px(25);
            head.setTextSize(textSz);
            String waiting = I18n.t("Individual cell voltages not reported");
            float tw0 = head.measureText(waiting);
            if (tw0 > maxTextW && tw0 > 0f) {
                head.setTextSize(textSz * (maxTextW / tw0));
                tw0 = head.measureText(waiting);
            }
            float pw = Math.min(w - s.px(24), tw0 + s.px(64)), ph = s.px(68);
            r.set((w - pw) / 2f, (modsBottom - ph) / 2f, (w + pw) / 2f, (modsBottom + ph) / 2f);
            box(c, r, ph / 2f, s.bgDeep, s.line, 1, true);
            head.setColor(s.muted);
            c.drawText(waiting, (w - tw0) / 2f, r.centerY() - (head.ascent() + head.descent()) / 2f, head);
        }
        // the BMS strip on the front edge (reclaim full width on non-EX5 packs where the front strip is omitted)
        boolean showFrontStrip = VehicleProfile.hasEx5PackDrawing();
        float stripW = s.px(36);
        if (showFrontStrip) {
            r.set(0, 0, stripW, modsBottom);
            box(c, r, s.px(10), s.surface2, s.line, 1, false);
            front.setTextSize(s.px(16));
            front.setColor(s.muted2);
            c.save();
            c.rotate(-90, stripW / 2, modsBottom / 2);
            c.drawText(I18n.t("BMS \u00b7 FRONT"), stripW / 2, modsBottom / 2 + s.px(6), front);
            c.restore();
        }

        float x0 = showFrontStrip ? stripW + s.px(16) : 0f, blockW = (w - x0 - rowGap) / 2, blockH = (modsBottom - rowGap) / 2;
        List<CellsModel.Module> mods = model.modules;
        for (int i = 0; i < mods.size(); i++) {
            float bx = x0 + (i % 2) * (blockW + rowGap), by = (i / 2) * (blockH + rowGap);
            drawModule(c, mods.get(i), bx, by, blockW, blockH);
        }

        head.setTextSize(s.px(22));
        head.setColor(s.text);
        float base = infoTop + headH - s.px(8);
        c.drawText(I18n.t("Sensor temperatures"), 0, base, head);
        small.setTextSize(s.px(19));
        small.setColor(s.muted2);
        String note = I18n.t("Collected passively as the vehicle cycles its sensors.");
        c.drawText(note, w - small.measureText(note), base, small);
        float tw = (w - sGap * (sCols - 1)) / sCols;
        for (int i = 0; i < model.sensors.size(); i++) {
            float sx = (i % sCols) * (tw + sGap), sy = sensorTop + (i / sCols) * (tileH + sGap);
            r.set(sx, sy, sx + tw, sy + tileH);
            tile(c, model.sensors.get(i), r, true);
        }
        if (motion.moving() || motion.hovering()) postInvalidateOnAnimation();
    }

    private void drawModule(Canvas c, CellsModel.Module m, float x, float y, float w, float h) {
        r.set(x, y, x + w, y + h);
        box(c, r, s.px(20), s.night ? 0xFF0A1622 : s.surface, s.line, 1, false);
        // Subtle top glass specular hairline inside each module frame
        stroke.setPathEffect(null);
        stroke.setStrokeWidth(Math.max(1, s.px(1)));
        stroke.setColor(s.night ? 0x24CCF0FF : 0xD9FFFFFF);
        c.drawLine(x + s.px(22), y + s.px(1), x + w - s.px(22), y + s.px(1), stroke);
        float padX = s.px(18), padY = s.px(16);
        head.setTextSize(s.px(28));
        head.setColor(s.text);
        float base = y + padY + s.px(26);
        c.drawText(m.name, x + padX, base, head);
        small.setTextSize(s.px(19));
        small.setColor(s.muted2);
        float hx = x + padX + head.measureText(m.name) + s.px(18);
        c.drawText(TextUtils.ellipsize(m.head, small, Math.max(0f, x + w - padX - hx), TextUtils.TruncateAt.END).toString(), hx, base, small);
        float gy = base + s.px(8) + s.px(10), gw = w - 2 * padX, gh = y + h - padY - gy;
        int[] mg = moduleGrid(m.tiles.size());
        int rows = mg[0], cols = mg[1];
        float gap = rows >= 5 ? s.px(6) : s.px(8);
        float tw = (gw - gap * (cols - 1)) / cols, th = (gh - gap * (rows - 1)) / rows;
        for (int pass = 0; pass < 2; pass++) { // raised tiles last, so they sit over their neighbours
            for (int i = 0; i < m.tiles.size(); i++) {
                CellsModel.Tile t = m.tiles.get(i);
                if ((motion.offset(t.cell - 1, now) > LIFTED) != (pass == 1)) continue;
                float tx = x + padX + (i % cols) * (tw + gap), ty = gy + (i / cols) * (th + gap);
                r.set(tx, ty, tx + tw, ty + th);
                movingTile(c, t, r);
            }
        }
    }

    private static final float LIFTED = .3f;

    /** A cell tile at its lift (1 = full): raised key with an edge and shadow, or sunk with a darker face. */
    private void movingTile(Canvas c, CellsModel.Tile t, RectF box) {
        int i = t.cell - 1;
        float u = motion.offset(i, now) / CellMotion.MAX_LIFT;
        float dy = u > 0 ? -u * s.px(16) : -u * s.px(5) / (CellMotion.MAX_SINK / CellMotion.MAX_LIFT);
        dy += motion.wave(i, now) * s.px(6);
        float scale = u > 0 ? 1 + .05f * u * (dangers[i] ? 1 : .5f) : 1;
        c.save();
        c.translate(0, dy);
        c.scale(scale, scale, box.centerX(), box.centerY());
        float radius = s.px(12);
        if (u > .015f) {
            float thick = u * s.px(10);
            if (dangers[i]) { // glow
                r2.set(box.left - s.px(5), box.top - s.px(5), box.right + s.px(5), box.bottom + s.px(5) + thick);
                fill.setColor(StatusStyle.alpha(s.danger, .22f));
                c.drawRoundRect(r2, radius + s.px(5), radius + s.px(5), fill);
            }
            // Layered soft shadow without setShadowLayer (avoids per-frame Skia blur RenderTargets on animated lift)
            float spread = u * s.px(8);
            float drop = u * s.px(10);
            r2.set(box.left - spread, box.top + thick + drop - spread * 0.4f,
                    box.right + spread, box.bottom + thick + drop + spread * 0.6f);
            fill.setColor(StatusStyle.alpha(0xff000000, (.14f + .12f * u) * u));
            c.drawRoundRect(r2, radius + spread, radius + spread, fill);
            r2.set(box.left, box.top + thick, box.right, box.bottom + thick);
            fill.setColor(SchematicReadings.shade(motion.color(i), .45f) | 0xff000000);
            c.drawRoundRect(r2, radius, radius, fill); // the key's edge
        }
        tile(c, t, box, false);
        if (u < -.01f) {
            fill.setColor(StatusStyle.alpha(0xff000000, Math.min(.35f, -u * .35f / (CellMotion.MAX_SINK / CellMotion.MAX_LIFT))));
            c.drawRoundRect(box, radius, radius, fill);
        }
        c.restore();
    }

    private void tile(Canvas c, CellsModel.Tile t, RectF box, boolean sensor) {
        int band = t.band;
        boolean nmc = !sensor && t.nmc;
        int bg = sensor ? (s.night ? 0xFF0A1622 : s.surface) : (s.night ? 0xFF0E1D2B : s.surface2);
        int border = band == CellsModel.WARN ? s.warn : band == CellsModel.DANGER ? s.danger
                : nmc ? StatusStyle.alpha(s.accent, band == CellsModel.WAIT ? 0.35f : (s.night ? 0.55f : 0.45f)) : s.line;
        float rad = s.px(12);
        RectF b = tileBox;
        b.set(box);
        if (band == CellsModel.DANGER) {
            box(c, b, rad, bg, 0, 0, false);
            box(c, b, rad, StatusStyle.alpha(s.danger, 0.14f), s.danger, 2, false);
        } else if (band == CellsModel.WARN) {
            box(c, b, rad, bg, 0, 0, false);
            box(c, b, rad, StatusStyle.alpha(s.warn, s.night ? 0.12f : 0.10f), s.warn, 1.5f, false);
        } else if (nmc && band == CellsModel.GOOD) {
            box(c, b, rad, bg, 0, 0, false);
            box(c, b, rad, StatusStyle.alpha(s.accent, s.night ? 0.14f : 0.08f), border, 1.2f, false);
        } else {
            box(c, b, rad, bg, border, 1, band == CellsModel.WAIT);
        }
        // Subtle bottom deviation accent strip on live cell tiles (deviation is in mV; WARN starts at 8 mV)
        if (!sensor && band != CellsModel.WAIT && b.height() >= s.px(32)) {
            int barCol = band == CellsModel.DANGER ? s.danger : band == CellsModel.WARN ? s.warn : (nmc ? s.accent : s.good);
            float devK = Double.isFinite(t.deviation) ? Math.min(1f, (float) Math.abs(t.deviation) / 8f) : 0f;
            float barA = band == CellsModel.GOOD ? (s.night ? 0.22f + 0.38f * devK : 0.26f + 0.38f * devK) : 0.90f;
            float barH = Math.max(2f, s.px(band == CellsModel.GOOD ? 2.5f : 3.5f));
            float insetX = Math.min(s.px(8), b.width() * 0.14f);
            r2.set(b.left + insetX, b.bottom - barH - s.px(1.5f), b.right - insetX, b.bottom - s.px(1.5f));
            fill.setColor(StatusStyle.alpha(barCol, barA));
            c.drawRoundRect(r2, barH / 2f, barH / 2f, fill);
        }
        float padX = Math.min(s.px(10), b.width() * 0.12f), inner = Math.max(0, b.width() - 2 * padX);
        float valueSize = Math.min(s.px(28), b.height() * 0.4f), labelSize = Math.min(s.px(18), b.height() * 0.26f);
        label.setTextSize(labelSize);
        label.setColor(s.muted2);
        value.setTextSize(valueSize);
        float measured = value.measureText(t.text);
        if (measured > inner && inner > 0) {
            valueSize *= inner / measured;
            value.setTextSize(valueSize);
        }
        value.setColor(sensor ? valueColor(band) : motion.color(t.cell - 1)); // cells blend toward the new band colour
        float block = labelSize + s.px(4) + valueSize;
        float top = b.centerY() - block / 2;
        float markW = 0f;
        if (!t.mark.isEmpty()) {
            mark.setTextSize(Math.min(s.px(17), b.height() * 0.24f));
            int markCol = t.mark.contains("\u25bc") ? s.accent
                    : band == CellsModel.DANGER ? s.danger
                    : band == CellsModel.WARN ? s.warn : s.text;
            mark.setColor(markCol);
            markW = mark.measureText(t.mark) + s.px(3);
        }
        float labelAvail = Math.max(0f, inner - markW);
        String drawnLabel = TextUtils.ellipsize(t.label, label, labelAvail, TextUtils.TruncateAt.END).toString();
        float labelBase = top + labelSize * 0.8f;
        c.drawText(drawnLabel, b.left + padX, labelBase, label);
        if (nmc && inner > 0) {
            float labelW = label.measureText(drawnLabel);
            float tagGap = Math.max(s.px(3), labelSize * 0.24f);
            float tagAvail = inner - labelW - markW - tagGap;
            String tag = I18n.t("NCM");
            chip.setTextSize(Math.min(s.px(13), labelSize * 0.78f));
            chip.setColor(s.accent);
            if (chip.measureText(tag) <= tagAvail) {
                c.drawText(tag, b.left + padX + labelW + tagGap, labelBase, chip);
            } else if (tagAvail >= s.px(6)) {
                float rDot = Math.min(s.px(2.5f), labelSize * 0.16f);
                fill.setColor(s.accent);
                c.drawCircle(b.left + padX + labelW + tagGap + rDot, top + labelSize * 0.45f, rDot, fill);
            }
        }
        c.drawText(TextUtils.ellipsize(t.text, value, inner, TextUtils.TruncateAt.END).toString(),
                b.left + padX, top + labelSize + s.px(4) + valueSize * 0.8f, value);
        if (!t.mark.isEmpty()) {
            float markBase = Math.min(b.top + s.px(8) + mark.getTextSize() * 0.8f, labelBase);
            c.drawText(t.mark, b.right - padX, markBase, mark);
        }
    }

    private void box(Canvas c, RectF b, float radius, int bg, int border, float strokeDp, boolean dashed) {
        fill.setColor(bg);
        c.drawRoundRect(b, radius, radius, fill);
        if (strokeDp <= 0) return;
        float sw = Math.max(1, s.px(strokeDp));
        stroke.setStrokeWidth(sw);
        stroke.setColor(border);
        stroke.setPathEffect(dashed ? dash : null);
        inset.set(b.left + sw / 2, b.top + sw / 2, b.right - sw / 2, b.bottom - sw / 2);
        c.drawRoundRect(inset, radius, radius, stroke);
    }
}
