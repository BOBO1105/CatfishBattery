package com.catfish.battery;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Data page: every value from the car and every worked-out figure (DataSheet), with its source and how it is worked
 * out, grouped; "Export table" writes it, with all cell voltages and sensor temperatures, as CSV to
 * Download/CatfishBattery. Refreshed every 3 s while shown, off the UI thread.
 */
final class DataPage extends FrameLayout {
    private static final String TAG = "CatfishBattery";
    private static final long RELOAD_MS = 3000L;
    private static final float[] WEIGHTS = { 1.15f, 1f, 1.35f, 2.2f };

    private final ChargingUi ui;
    private final TextView kicker;
    private final LinearLayout table;
    private boolean visible, exporting;
    private int generation;
    private final Runnable tick = this::tick;

    DataPage(Context context) {
        super(context);
        ui = new ChargingUi(context);
        LinearLayout card = ui.card();
        addView(card, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = ui.row();
        head.setMinimumHeight(ui.dp(76));
        LinearLayout titles = ui.column();
        titles.addView(ui.title("Data"));
        kicker = ui.kicker();
        ChargingUi.set(kicker, "Every value from the car and how each figure is worked out");
        titles.addView(kicker);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button export = ui.button("Export table", 24, true);
        export.setMinWidth(ui.dp(220));
        export.setOnClickListener(v -> export());
        head.addView(export);
        LinearLayout.LayoutParams headLp = ChargingUi.fillWidth();
        headLp.bottomMargin = ui.dp(16);
        card.addView(head, headLp);

        LinearLayout panel = ui.column();
        ui.panel(panel);
        panel.setPadding(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(12));
        panel.addView(line(new String[] { I18n.t("Item"), I18n.t("Value"), I18n.t("Source"), I18n.t("How it is worked out") }, true));
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(true);
        table = ui.column();
        scroll.addView(table, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, ChargingUi.fillHeight());
        card.addView(panel, ChargingUi.fillHeight());
    }

    void setVisibleNow(boolean visible) {
        this.visible = visible;
        removeCallbacks(tick);
        if (visible) tick();
    }

    private void tick() {
        if (!visible) return;
        load();
        postDelayed(tick, RELOAD_MS);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private static JSONObject data() {
        try { return new JSONObject(BatteryDataHub.dataJson()); }
        catch (Exception e) { return new JSONObject(); }
    }

    private void load() {
        final int gen = ++generation;
        ChargingUi.background(() -> {
            List<DataSheet.Row> rows = DataSheet.rows(data(), false);
            post(() -> { if (gen == generation && visible) render(rows); });
        });
    }

    private void render(List<DataSheet.Row> rows) {
        table.removeAllViews();
        String group = null;
        for (DataSheet.Row r : rows) {
            if (!r.group.equals(group)) {
                group = r.group;
                TextView g = ui.oneLine(ui.text(24, ui.accent, 700));
                ChargingUi.set(g, group);
                g.setPadding(0, ui.dp(table.getChildCount() == 0 ? 8 : 22), 0, ui.dp(6));
                table.addView(g);
            } else {
                table.addView(ui.divider(false));
            }
            table.addView(line(new String[] { r.item, r.value, r.source, r.how }, false));
        }
    }

    private LinearLayout line(String[] cells, boolean header) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(ui.dp(header ? 44 : 52));
        for (int i = 0; i < cells.length; i++) {
            TextView t = header ? ui.label(20) : ui.text(i == 1 ? 23 : 20, i == 1 ? ui.text : i == 0 ? ui.text : ui.muted, i == 1 ? 700 : 400);
            if (!header && i >= 2) t.setLineSpacing(ui.dp(2), 1f);
            t.setText(cells[i]); // already in the app language (DataSheet)
            t.setPadding(0, ui.dp(6), ui.dp(16), ui.dp(6));
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, WEIGHTS[i]));
        }
        return row;
    }

    /** The table plus every cell and sensor, as CSV in Download/CatfishBattery (MediaStore: no storage permission). */
    void export() {
        if (exporting) return;
        exporting = true;
        final Context app = getContext().getApplicationContext();
        ChargingUi.background(() -> {
            String message;
            try {
                Date now = new Date();
                String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(now);
                String name = "catfish-battery-data-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(now) + ".csv";
                String csv = DataSheet.csv(DataSheet.rows(data(), true), stamp);
                write(app.getContentResolver(), name, csv);
                message = I18n.f("Saved to Download/CatfishBattery/%s", name);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Data export failed", e);
                message = I18n.t("Export failed") + ": " + e.getMessage();
            }
            final String text = message;
            post(() -> {
                exporting = false;
                Toast.makeText(app, text, Toast.LENGTH_LONG).show();
            });
        });
    }

    static void write(ContentResolver resolver, String name, String csv) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, "text/csv");
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CatfishBattery");
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("no Downloads entry");
        try (OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null) throw new IOException("Downloads entry not writable");
            out.write(new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF }); // UTF-8 BOM: spreadsheet apps read the Chinese
            out.write(csv.getBytes(StandardCharsets.UTF_8));
        }
    }
}
