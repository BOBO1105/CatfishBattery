package com.catfish.battery;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The two exports, from the Data page and from Settings > Totals & reset (owner, 2026-12-01), both to
 * Download/CatfishBattery through MediaStore (no storage permission):
 * current data, the Data table with every cell and sensor as CSV; and all history, every stored table as one JSON
 * document (HistoryExport) to hand to an AI. Each runs off the UI thread and ends with a toast naming the file.
 */
final class Exports {
    private static final String TAG = "CatfishBattery";
    private static volatile boolean running;

    private Exports() { }

    /** The current readings with their sources: catfish-battery-data-&lt;time&gt;.csv. */
    static void current(Context context) { run(context, false); }

    /** Every stored table: catfish-battery-history-&lt;time&gt;.json. */
    static void history(Context context) { run(context, true); }

    private static void run(Context context, boolean history) {
        if (running) return;
        running = true;
        final Context app = context.getApplicationContext();
        if (history) Toast.makeText(app, I18n.t("Exporting all history…"), Toast.LENGTH_SHORT).show();
        ChargingUi.background(() -> {
            String message;
            try {
                Date now = new Date();
                String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(now);
                String name;
                if (history) {
                    name = "catfish-battery-history-" + stamp + ".json";
                    try (Writer w = open(app.getContentResolver(), name, "application/json", false)) { BatteryDataHub.writeHistory(w); }
                } else {
                    name = "catfish-battery-data-" + stamp + ".csv";
                    JSONObject data;
                    JSONArray sessions;
                    try { data = new JSONObject(BatteryDataHub.dataJson()); } catch (Exception e) { data = new JSONObject(); }
                    try { sessions = new JSONObject(BatteryDataHub.sessionsJson()).optJSONArray("sessions"); } catch (Exception e) { sessions = null; }
                    String csv = DataSheet.csv(DataSheet.rows(data, sessions, true),
                            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(now));
                    try (Writer w = open(app.getContentResolver(), name, "text/csv", true)) { w.write(csv); }
                }
                message = I18n.f("Saved to Download/CatfishBattery/%s", name);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Export failed", e);
                message = I18n.t("Export failed") + ": " + e.getMessage();
            }
            final String text = message;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                running = false;
                Toast.makeText(app, text, Toast.LENGTH_LONG).show();
            });
        });
    }

    /** A new file in Download/CatfishBattery; CSV gets a UTF-8 BOM so spreadsheet apps read the Chinese. */
    private static Writer open(ContentResolver resolver, String name, String mime, boolean bom) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, mime);
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CatfishBattery");
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("no Downloads entry");
        OutputStream out = resolver.openOutputStream(uri);
        if (out == null) throw new IOException("Downloads entry not writable");
        if (bom) out.write(new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF });
        return new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), 1 << 16);
    }
}
