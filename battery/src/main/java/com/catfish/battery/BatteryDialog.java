package com.catfish.battery;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Styled car-native modal dialogs sharing {@link ChargingUi}'s Navy Cyan / Day palette, rounded card framing and large
 * touch targets (76 dp buttons), replacing plain system {@code AlertDialog} chrome so modals stay consistent across ROMs.
 */
final class BatteryDialog {
    private static final int DIALOG_WIDTH_DP = 1080;
    private static final int ICON_SHIELD = 0;
    private static final int ICON_GAUGE = 1;

    private BatteryDialog() { }

    /** EVCC Open API authorization prompt shown when EVCC mode is active but EVCC has not yet authorized this app. */
    static Dialog showEvccAuthorization(Context context, Runnable onAuthorize) {
        ChargingUi ui = new ChargingUi(context);
        Modal modal = createModal(context, ui, DIALOG_WIDTH_DP, false);
        LinearLayout card = modal.card;

        // Header: shield badge + title/subtitle + waiting status pill
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(iconBadge(context, ui, ICON_SHIELD), new LinearLayout.LayoutParams(ui.dp(64), ui.dp(64)));

        LinearLayout titles = ui.column();
        TextView title = ui.text(32, ui.text, 750);
        ChargingUi.set(title, "EVCC Open API is not authorized");
        titles.addView(title);
        TextView sub = ui.oneLine(ui.text(21, ui.muted, 500));
        sub.setPadding(0, ui.dp(6), 0, 0);
        ChargingUi.set(sub, "Current channel: EVCC Open API");
        titles.addView(sub);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = ui.dp(20);
        titleLp.rightMargin = ui.dp(16);
        head.addView(titles, titleLp);

        TextView pill = ui.text(20, ui.night ? 0xFFF2B86D : 0xFFB45309, 650);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setMinHeight(ui.dp(46));
        pill.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8));
        pill.setBackground(ui.box(
                ui.night ? 0x14F2B86D : 0x24F59E0B,
                ui.night ? 0x59F2B86D : 0,
                999));
        ChargingUi.set(pill, "●  " + I18n.t("Waiting for authorization"));
        head.addView(pill, ChargingUi.wrap());
        card.addView(head, ChargingUi.fillWidth());

        // Concise status explanation
        TextView desc = ui.text(23, ui.night ? 0xFFC7D9E8 : 0xFF334A60, 400);
        desc.setLineSpacing(ui.dp(6), 1f);
        ChargingUi.set(desc, "EVCC has not granted Open API permissions yet. Until then, the app reads available data through built-in channels.");
        LinearLayout.LayoutParams descLp = ChargingUi.fillWidth();
        descLp.topMargin = ui.dp(24);
        card.addView(desc, descLp);

        // Numbered steps panel
        LinearLayout steps = innerPanel(ui);
        LinearLayout.LayoutParams stepsLp = ChargingUi.fillWidth();
        stepsLp.topMargin = ui.dp(20);
        steps.addView(stepRow(ui, "1", I18n.t("Tap Authorize in EVCC below to open the permission page"), false));
        steps.addView(stepRow(ui, "2", highlightAllPermissions(ui), true));
        steps.addView(stepRow(ui, "3", I18n.t("Return to Catfish Battery to resume live updates automatically"), true));
        card.addView(steps, stepsLp);

        // Footer: safety assurance + Later / Authorize buttons
        LinearLayout actions = ui.row();
        LinearLayout.LayoutParams actionsLp = ChargingUi.fillWidth();
        actionsLp.topMargin = ui.dp(28);
        TextView note = ui.text(19, ui.muted2, 500);
        note.setPadding(0, 0, ui.dp(20), 0);
        ChargingUi.set(note, "Never writes vehicle properties; Shell is only used to open TCAM local bridge when enabled");
        actions.addView(note, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button later = ui.button("Later", 24, false);
        later.setMinWidth(ui.dp(150));
        later.setOnClickListener(v -> modal.dialog.dismiss());
        actions.addView(later, ChargingUi.wrap());

        Button auth = ui.button("Authorize in EVCC", 25, true);
        auth.setMinWidth(ui.dp(240));
        auth.setOnClickListener(v -> {
            modal.dialog.dismiss();
            if (onAuthorize != null) onAuthorize.run();
        });
        LinearLayout.LayoutParams authLp = ChargingUi.wrap();
        authLp.leftMargin = ui.dp(16);
        actions.addView(auth, authLp);

        modal.frame.addView(actions, actionsLp);
        modal.dialog.show();
        return modal.dialog;
    }

    /** CAN odometer signal override dialog used from Settings > Data connection. */
    static Dialog showCanOdometer(Context context, View formBody, java.util.function.BooleanSupplier onSave) {
        ChargingUi ui = new ChargingUi(context);
        Modal modal = createModal(context, ui, DIALOG_WIDTH_DP, true);
        LinearLayout card = modal.card;

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(iconBadge(context, ui, ICON_GAUGE), new LinearLayout.LayoutParams(ui.dp(64), ui.dp(64)));

        LinearLayout titles = ui.column();
        TextView title = ui.text(32, ui.text, 750);
        ChargingUi.set(title, "CAN odometer");
        titles.addView(title);
        TextView sub = ui.oneLine(ui.text(21, ui.muted, 500));
        sub.setPadding(0, ui.dp(6), 0, 0);
        ChargingUi.set(sub, "EVCC CAN directory override");
        titles.addView(sub);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = ui.dp(20);
        head.addView(titles, titleLp);
        card.addView(head, ChargingUi.fillWidth());

        TextView desc = ui.text(22, ui.night ? 0xFFC7D9E8 : 0xFF334A60, 400);
        desc.setLineSpacing(ui.dp(6), 1f);
        ChargingUi.set(desc, "Enter the global total-mileage signal from the EVCC CAN directory. IDs may be decimal or start with 0x. Leave empty for automatic detection.");
        LinearLayout.LayoutParams descLp = ChargingUi.fillWidth();
        descLp.topMargin = ui.dp(22);
        card.addView(desc, descLp);

        LinearLayout panel = innerPanel(ui);
        panel.addView(formBody, ChargingUi.fillWidth());
        LinearLayout.LayoutParams panelLp = ChargingUi.fillWidth();
        panelLp.topMargin = ui.dp(20);
        card.addView(panel, panelLp);

        LinearLayout actions = ui.row();
        LinearLayout.LayoutParams actionsLp = ChargingUi.fillWidth();
        actionsLp.topMargin = ui.dp(26);
        actions.addView(ui.grow());

        Button cancel = ui.button("Cancel", 24, false);
        cancel.setMinWidth(ui.dp(160));
        cancel.setOnClickListener(v -> modal.dialog.dismiss());
        actions.addView(cancel, ChargingUi.wrap());

        Button save = ui.button("Save", 25, true);
        save.setMinWidth(ui.dp(200));
        save.setOnClickListener(v -> {
            if (onSave == null || onSave.getAsBoolean()) modal.dialog.dismiss();
        });
        LinearLayout.LayoutParams saveLp = ChargingUi.wrap();
        saveLp.leftMargin = ui.dp(16);
        actions.addView(save, saveLp);

        modal.frame.addView(actions, actionsLp);
        modal.dialog.show();
        return modal.dialog;
    }

    /**
     * Shown once after TCAM SSH connects successfully when pre-TCAM history exists: offers to clear inaccurate
     * non-TCAM history while assuring the driver that TCAM and non-TCAM data stay strictly isolated either way.
     */
    static Dialog showTcamCleanupPrompt(Context context, Runnable onClear, Runnable onKeep) {
        ChargingUi ui = new ChargingUi(context);
        Modal modal = createModal(context, ui, DIALOG_WIDTH_DP, false);
        LinearLayout card = modal.card;

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(iconBadge(context, ui, ICON_SHIELD), new LinearLayout.LayoutParams(ui.dp(64), ui.dp(64)));

        LinearLayout titles = ui.column();
        TextView title = ui.text(32, ui.text, 750);
        ChargingUi.set(title, "TCAM connected · clear pre-TCAM history?");
        titles.addView(title);
        TextView sub = ui.oneLine(ui.text(21, ui.muted, 500));
        sub.setPadding(0, ui.dp(6), 0, 0);
        ChargingUi.set(sub, "TCAM and non-TCAM data are kept strictly separate");
        titles.addView(sub);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = ui.dp(20);
        head.addView(titles, titleLp);
        card.addView(head, ChargingUi.fillWidth());

        TextView desc = ui.text(23, ui.night ? 0xFFC7D9E8 : 0xFF334A60, 400);
        desc.setLineSpacing(ui.dp(6), 1f);
        ChargingUi.set(desc, "Historical records collected before TCAM was connected may rely on coarse estimates. Would you like to clear those pre-TCAM records?");
        LinearLayout.LayoutParams descLp = ChargingUi.fillWidth();
        descLp.topMargin = ui.dp(24);
        card.addView(desc, descLp);

        LinearLayout steps = innerPanel(ui);
        LinearLayout.LayoutParams stepsLp = ChargingUi.fillWidth();
        stepsLp.topMargin = ui.dp(20);
        steps.addView(stepRow(ui, "1", I18n.t("Clearing removes pre-TCAM driving logs, charging history, totals, and estimated capacity calibration"), false));
        steps.addView(stepRow(ui, "2", I18n.t("Your settings, charger prices, and TCAM credentials are always preserved"), true));
        steps.addView(stepRow(ui, "3", I18n.t("Even if kept, pre-TCAM records are isolated and never mixed into TCAM calculations or charts"), true));
        card.addView(steps, stepsLp);

        LinearLayout actions = ui.row();
        LinearLayout.LayoutParams actionsLp = ChargingUi.fillWidth();
        actionsLp.topMargin = ui.dp(28);
        actions.addView(ui.grow());

        Button keep = ui.button("Keep history", 24, false);
        keep.setMinWidth(ui.dp(190));
        keep.setOnClickListener(v -> {
            modal.dialog.dismiss();
            if (onKeep != null) onKeep.run();
        });
        actions.addView(keep, ChargingUi.wrap());

        Button clear = ui.button("Clear pre-TCAM data", 25, true);
        clear.setMinWidth(ui.dp(240));
        clear.setOnClickListener(v -> {
            modal.dialog.dismiss();
            if (onClear != null) onClear.run();
        });
        LinearLayout.LayoutParams clearLp = ChargingUi.wrap();
        clearLp.leftMargin = ui.dp(16);
        actions.addView(clear, clearLp);

        modal.frame.addView(actions, actionsLp);
        modal.dialog.setOnCancelListener(d -> { if (onKeep != null) onKeep.run(); });
        modal.dialog.show();
        return modal.dialog;
    }

    private static final class Modal {
        final Dialog dialog;
        final LinearLayout card;
        final LinearLayout frame;

        Modal(Dialog dialog, LinearLayout card, LinearLayout frame) {
            this.dialog = dialog;
            this.card = card;
            this.frame = frame;
        }
    }

    private static Modal createModal(Context context, ChargingUi ui, int widthDp, boolean hasInput) {
        Dialog dialog = new Dialog(context, R.style.BatteryDialogTheme);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        FrameLayout root = new FrameLayout(context);
        root.setOnClickListener(v -> dialog.dismiss());

        LinearLayout frame = ui.column();
        frame.setClickable(true);
        GradientDrawable bg = ui.night
                ? new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] { 0xFF101F2D, 0xFF0A1520 })
                : new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] { 0xFFFFFFFF, 0xFFF8FBFD });
        bg.setCornerRadius(ui.dp(28));
        bg.setStroke(Math.max(1, ui.dp(1)), ui.night ? 0x3D4CC9F0 : ui.cardEdge);
        frame.setBackground(bg);
        frame.setPadding(ui.dp(40), ui.dp(34), ui.dp(40), ui.dp(32));

        // Only the body scrolls in a short window. Actions remain outside it and visible above the keyboard.
        LinearLayout card = ui.column();
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        scroll.addView(card, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        frame.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        int maxWidth = context.getResources().getDisplayMetrics().widthPixels - ui.dp(96);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                Math.min(ui.dp(widthDp), Math.max(1, maxWidth)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        cardLp.leftMargin = cardLp.rightMargin = ui.dp(48);
        cardLp.topMargin = cardLp.bottomMargin = ui.dp(24);
        root.addView(frame, cardLp);

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // A floating OEM dialog can be panned behind its keyboard without resizing. Use the app's available
            // window and let the centered ScrollView shrink when the IME takes space, keeping all actions reachable.
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setGravity(Gravity.CENTER);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(ui.night ? 0.68f : 0.45f);
            if (hasInput) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return new Modal(dialog, card, frame);
    }

    private static LinearLayout innerPanel(ChargingUi ui) {
        LinearLayout panel = ui.column();
        panel.setBackground(ui.box(
                ui.night ? 0x08FFFFFF : 0xFFF2F6FA,
                ui.night ? 0x244CC9F0 : 0xFFDBE4EE,
                20));
        panel.setPadding(ui.dp(26), ui.dp(22), ui.dp(26), ui.dp(22));
        return panel;
    }

    private static LinearLayout stepRow(ChargingUi ui, String number, CharSequence text, boolean withTopGap) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (withTopGap) {
            LinearLayout.LayoutParams lp = ChargingUi.fillWidth();
            lp.topMargin = ui.dp(16);
            row.setLayoutParams(lp);
        } else {
            row.setLayoutParams(ChargingUi.fillWidth());
        }
        TextView badge = ui.text(19, ui.night ? 0xFF4CC9F0 : 0xFF205CA9, 750);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(ui.box(ui.night ? 0x294CC9F0 : 0x1F2A74D6, 0, 999));
        badge.setText(number);
        row.addView(badge, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));

        TextView label = ui.text(22, ui.text, 500);
        label.setLineSpacing(ui.dp(4), 1f);
        label.setText(text);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textLp.leftMargin = ui.dp(16);
        row.addView(label, textLp);
        return row;
    }

    private static CharSequence highlightAllPermissions(ChargingUi ui) {
        String token = I18n.t("All permissions");
        String full = I18n.f("Select %s and save", token);
        int at = full.indexOf(token);
        if (at < 0) return full;
        SpannableStringBuilder sb = new SpannableStringBuilder(full);
        int fill = ui.night ? 0x2685DAA4 : 0x1F178657;
        int ink = ui.night ? 0xFF85DAA4 : 0xFF178657;
        sb.setSpan(new PillSpan(fill, ink, ui.dp(8), ui.dp(10), ui.dp(3)),
                at, at + token.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sb;
    }

    private static View iconBadge(Context context, ChargingUi ui, int kind) {
        boolean shield = kind == ICON_SHIELD;
        int tint = shield ? (ui.night ? 0xFFF2B86D : 0xFFC96A00) : (ui.night ? 0xFF4CC9F0 : 0xFF2A74D6);
        int fill = shield ? (ui.night ? 0x24F2B86D : 0x1AD97706) : (ui.night ? 0x214CC9F0 : 0x1A2A74D6);
        int edge = shield ? (ui.night ? 0x52F2B86D : 0x40D97706) : (ui.night ? 0x4D4CC9F0 : 0x402A74D6);
        BadgeIconView v = new BadgeIconView(context, kind, tint);
        v.setBackground(ui.box(fill, edge, 18));
        return v;
    }

    /** Crisp vector badge icon (shield-alert or odometer gauge) drawn cleanly at any DPI. */
    @android.annotation.SuppressLint("ViewConstructor")
    private static final class BadgeIconView extends View {
        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF arc = new RectF();

        BadgeIconView(Context context, int kind, int color) {
            super(context);
            this.kind = kind;
            paint.setColor(color);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h);
            if (s <= 0) return;
            float cx = w * 0.5f, cy = h * 0.5f;
            float sw = Math.max(2f, s * 0.055f);
            paint.setStrokeWidth(sw);
            if (kind == ICON_SHIELD) {
                float r = s * 0.24f;
                path.rewind();
                path.moveTo(cx, cy - r * 1.12f);
                path.lineTo(cx + r * 0.95f, cy - r * 0.72f);
                path.lineTo(cx + r * 0.95f, cy + r * 0.05f);
                path.quadTo(cx + r * 0.92f, cy + r * 0.78f, cx, cy + r * 1.15f);
                path.quadTo(cx - r * 0.92f, cy + r * 0.78f, cx - r * 0.95f, cy + r * 0.05f);
                path.lineTo(cx - r * 0.95f, cy - r * 0.72f);
                path.close();
                paint.setStyle(Paint.Style.STROKE);
                c.drawPath(path, paint);
                c.drawLine(cx, cy - r * 0.36f, cx, cy + r * 0.16f, paint);
                paint.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy + r * 0.52f, sw * 0.62f, paint);
            } else {
                float r = s * 0.26f;
                arc.set(cx - r, cy - r * 0.85f, cx + r, cy + r * 1.15f);
                paint.setStyle(Paint.Style.STROKE);
                c.drawArc(arc, 150, 240, false, paint);
                c.drawLine(cx, cy + r * 0.22f, cx + r * 0.48f, cy - r * 0.34f, paint);
                paint.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy + r * 0.22f, sw * 0.75f, paint);
            }
        }
    }

    /** Inline rounded green pill highlight for the recommended "Read-only" permission token. */
    private static final class PillSpan extends ReplacementSpan {
        private final int bg, fg;
        private final float radius, padX, padY;
        private final RectF box = new RectF();

        PillSpan(int bg, int fg, float radius, float padX, float padY) {
            this.bg = bg;
            this.fg = fg;
            this.radius = radius;
            this.padX = padX;
            this.padY = padY;
        }

        @Override public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            boolean wasBold = paint.isFakeBoldText();
            paint.setFakeBoldText(true);
            int w = Math.round(paint.measureText(text, start, end) + 2 * padX + padX * 0.6f);
            paint.setFakeBoldText(wasBold);
            return w;
        }

        @Override public void draw(Canvas canvas, CharSequence text, int start, int end, float x, int top, int y, int bottom, Paint paint) {
            boolean wasBold = paint.isFakeBoldText();
            int oldColor = paint.getColor();
            paint.setFakeBoldText(true);
            float tw = paint.measureText(text, start, end);
            float margin = padX * 0.3f;
            Paint.FontMetrics fm = paint.getFontMetrics();
            box.set(x + margin, y + fm.ascent - padY, x + margin + tw + 2 * padX, y + fm.descent + padY);
            paint.setColor(bg);
            canvas.drawRoundRect(box, radius, radius, paint);
            paint.setColor(fg);
            canvas.drawText(text, start, end, x + margin + padX, y, paint);
            paint.setColor(oldColor);
            paint.setFakeBoldText(wasBold);
        }
    }
}
