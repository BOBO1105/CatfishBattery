package com.catfish.battery;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.lang.ref.WeakReference;

/**
 * The charge-end prompt (owner, 2026-12-01; Settings > Preferences, off by default). When the logger writes a finished
 * charge (plug out and nothing going in for a minute) and the prompt is on, the charge is kept as pending: an open
 * Battery window shows the form at once, otherwise a notification asks, and the form opens the next time the app
 * comes to the front. Closing the form in any way (saved, later, cancelled) ends the prompt for that charge.
 */
final class ChargePrompt {
    private static final String PREFS = "charge_prompt", KEY = "pending", CHANNEL = "charge_prompt";
    static final int NOTIFY_ID = 9004;
    /** Set while a Battery window is in front (onResume .. onPause). */
    static volatile WeakReference<BatteryActivity> front;

    private ChargePrompt() { }

    /** From the logger's thread: a charge that started at {@code start} was just recorded. */
    static void closed(Context app, long start) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY, start).apply();
        BatteryActivity a = front == null ? null : front.get();
        if (a != null) a.runOnUiThread(a::checkChargePrompt);
        else notify(app, start);
    }

    /** The charge waiting for the driver, 0 when none. */
    static long pending(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY, 0L);
    }

    static void clear(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply();
        try { c.getSystemService(NotificationManager.class).cancel(NOTIFY_ID); }
        catch (RuntimeException e) { Log.w("CatfishBattery", "Charge prompt notification not cancelled", e); }
    }

    private static void notify(Context app, long start) {
        try {
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, I18n.t("Charge finished"), NotificationManager.IMPORTANCE_HIGH));
            Intent open = new Intent(app, BatteryActivity.class).putExtra("page", "history").putExtra("entry", String.valueOf(start))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent tap = PendingIntent.getActivity(app, (int) (start % 100000), open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            nm.notify(NOTIFY_ID, new Notification.Builder(app, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                    .setContentTitle(I18n.t("Charge finished"))
                    .setContentText(I18n.t("Tap to type the amount paid and the kWh the charger showed"))
                    .setContentIntent(tap).setAutoCancel(true).build());
        } catch (RuntimeException e) {
            Log.w("CatfishBattery", "Charge prompt notification failed", e);
        }
    }
}
