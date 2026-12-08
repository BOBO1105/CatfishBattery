package com.catfish.battery;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Foreground service that holds {@link BatteryDataHub} when "Auto-start & keep alive" is enabled,
 * so trips, charges and SOH are logged at low background cadence while no page is open.
 * Also listens for screen/power/STR wake events to gently revive half-open vehicle streams after
 * head-unit deep sleep.
 */
public final class BatteryService extends Service {
    private static final String TAG = "CatfishBattery";
    private static final String CHANNEL = "battery_logger";
    private static final int NOTIFICATION_ID = 9002;

    private static volatile boolean running;
    private static volatile boolean explicitStop;

    private boolean holding;
    private boolean wakeRegistered;
    private final BroadcastReceiver wakeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || !BackgroundMonitor.isEnabled(context)) return;
            BatteryDataHub.onSystemWake(intent.getAction());
        }
    };

    static boolean isRunning() { return running; }

    static void start(Context context) {
        if (context == null) return;
        if (!BackgroundMonitor.isEnabled(context) || !BackgroundMonitor.isUserUnlocked(context)) return;
        explicitStop = false;
        try {
            context.startForegroundService(new Intent(context, BatteryService.class));
        } catch (RuntimeException e) {
            Log.w(TAG, "Battery service could not start: " + e.getMessage());
        }
    }

    static void stop(Context context) {
        explicitStop = true;
        if (context == null) return;
        BackgroundMonitor.cancelAll(context);
        try {
            context.stopService(new Intent(context, BatteryService.class));
        } catch (RuntimeException e) {
            Log.w(TAG, "Battery service could not stop: " + e.getMessage());
        }
    }

    @Override protected void attachBaseContext(Context base) { super.attachBaseContext(I18n.wrap(base)); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Always enter foreground promptly on Android 8+ to satisfy the startForegroundService contract.
        startForeground(NOTIFICATION_ID, buildNotification());
        if (!BackgroundMonitor.isEnabled(this)) {
            explicitStop = true;
            BackgroundMonitor.cancelAll(this);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        explicitStop = false;
        running = true;
        BackgroundMonitor.onServiceStarted();
        BackgroundMonitor.scheduleWatchdog(this);
        registerWakeReceiver();
        if (!holding) {
            BatteryDataHub.acquire(this);
            holding = true;
        } else {
            BatteryDataHub.onSystemWake("service");
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    getString(R.string.battery_service_running), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, BatteryActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle(getString(R.string.battery_service_running))
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(open)
                .setOngoing(true);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag") // API 33+ passes RECEIVER_EXPORTED explicitly
    private void registerWakeReceiver() {
        if (wakeRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction("ecarx.intent.action.STR_WAKEUP");
        filter.addAction("com.ecarx.power.action.STR_WAKEUP");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(wakeReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(wakeReceiver, filter);
            }
            wakeRegistered = true;
        } catch (RuntimeException e) {
            Log.d(TAG, "Wake receiver registration skipped: " + e.getMessage());
        }
    }

    private void unregisterWakeReceiver() {
        if (!wakeRegistered) return;
        wakeRegistered = false;
        try {
            unregisterReceiver(wakeReceiver);
        } catch (RuntimeException ignored) { }
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        if (!explicitStop && BackgroundMonitor.isEnabled(this)) {
            BackgroundMonitor.scheduleRecovery(this);
        } else {
            stopSelf();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        unregisterWakeReceiver();
        running = false;
        if (holding) {
            BatteryDataHub.release();
            holding = false;
        }
        if (!explicitStop && BackgroundMonitor.isEnabled(this)) {
            BackgroundMonitor.scheduleRecovery(this);
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
