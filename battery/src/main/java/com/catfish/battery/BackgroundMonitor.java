package com.catfish.battery;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.util.Log;

/**
 * Auto-start / background keep-alive preference, moderate watchdog scheduling (survives reboot and
 * deep-sleep/STR wake without aggressive battery-draining hacks), and foreground/background adaptive
 * polling cadence policy.
 *
 * <p>Policy calculations and {@link CellDecodeGate} are pure Java so they run directly on the JVM.
 */
final class BackgroundMonitor {
    private static final String TAG = "CatfishBattery";
    static final String PREFS = "battery_ui";
    static final String KEY_ENABLED = "auto_start_keep_alive";
    static final String ACTION_RECOVERY = "com.catfish.battery.ACTION_KEEP_ALIVE_RECOVERY";

    static final int JOB_ID_PERIODIC = 9101;
    static final int JOB_ID_RECOVERY = 9102;
    private static final int ALARM_REQUEST_CODE = 9103;

    /** Standard Android periodic JobScheduler floor (15 min): polite, Doze-aware, persisted across reboots. */
    static final long WATCHDOG_PERIOD_MS = 15L * 60_000L;
    static final long RECOVERY_MIN_LATENCY_MS = 3_000L;
    static final long RECOVERY_DEADLINE_MS = 15_000L;
    static final long ALARM_RECOVERY_DELAY_MS = 5_000L;

    // ---- Adaptive polling cadences (foreground vs background) ----
    static final long NATIVE_CAN_FG_MS = 600L;
    /** Stays safely under NativeCanSignals.FRESH_MS (3500 ms) so background logging never loses freshness. */
    static final long NATIVE_CAN_BG_MS = 2_500L;
    /** When EVCC already supplies live telemetry in background, probe native CAN MQTT gently. */
    static final long NATIVE_CAN_BG_EVCC_LIVE_MS = 15_000L;

    static final long TCAM_POLL_FG_MS = 5_000L;
    static final long TCAM_POLL_BG_MS = 15_000L;
    static final long TCAM_CATCH_RETRY_FG_MS = 10_000L;
    static final long TCAM_CATCH_RETRY_BG_MS = 30_000L;
    static final long TCAM_CATCH_CELL_FG_MS = 28_000L;
    static final long TCAM_CATCH_REFRESH_FG_MS = 300_000L;
    static final long TCAM_CATCH_REFRESH_BG_MS = 600_000L;

    static final long DX11_POLL_FG_MS = 5_000L;
    static final long DX11_POLL_BG_MS = 15_000L;

    static final long RANGE_PROBE_FG_MS = 20_000L;
    static final long RANGE_PROBE_BG_MS = 60_000L;

    static final long EVCC_FALLBACK_FG_S = 10L;
    static final long EVCC_FALLBACK_BG_S = 20L;

    /** Background cell-array multiplex duty cycle: collect for 15 s once every 120 s (~87.5% less decode work). */
    static final long CELL_BG_WINDOW_MS = 15_000L;
    static final long CELL_BG_CYCLE_MS = 120_000L;

    /** Wake/STR reconnection debounce and staleness thresholds. */
    static final long WAKE_DEBOUNCE_MS = 15_000L;
    static final long WAKE_STALE_MS = 45_000L;

    private static volatile boolean enabled = true;
    private static volatile boolean loaded;
    /** Defaults to true so standalone JVM unit tests run with full decoding unless explicitly toggled. */
    private static volatile boolean uiVisible = true;
    private static int resumedActivities;
    private static long lastWakeNudgeElapsedMs = Long.MIN_VALUE;

    private BackgroundMonitor() { }

    static boolean isEnabled() { return enabled; }

    /** Direct-boot safe preference read (defaults to {@code true}). */
    static boolean isEnabled(Context context) {
        if (context == null) return enabled;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        if (!loaded) {
            boolean value = readPersistedEnabled(app);
            enabled = value;
            loaded = true;
        }
        return enabled;
    }

    private static boolean readPersistedEnabled(Context app) {
        if (isUserUnlocked(app)) {
            try {
                SharedPreferences ce = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                if (ce != null && ce.contains(KEY_ENABLED)) return ce.getBoolean(KEY_ENABLED, true);
            } catch (RuntimeException ignored) { }
        }
        try {
            Context de = app.createDeviceProtectedStorageContext();
            if (de != null) {
                SharedPreferences dp = de.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                if (dp != null && dp.contains(KEY_ENABLED)) return dp.getBoolean(KEY_ENABLED, true);
            }
        } catch (RuntimeException ignored) { }
        return true;
    }

    /** Persists the toggle (CE + DE storage), updates {@link BootReceiver}, and starts/stops keep-alive at once. */
    static void setEnabled(Context context, boolean on) {
        enabled = on;
        loaded = true;
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        if (isUserUnlocked(app)) {
            try {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply();
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not save keep-alive pref (CE)", e);
            }
        }
        try {
            Context de = app.createDeviceProtectedStorageContext();
            if (de != null) {
                de.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply();
            }
        } catch (RuntimeException ignored) { }
        setBootReceiverEnabled(app, on);
        if (on) {
            scheduleWatchdog(app);
            BatteryService.start(app);
        } else {
            cancelAll(app);
            BatteryService.stop(app);
        }
    }

    private static void setBootReceiverEnabled(Context app, boolean on) {
        try {
            PackageManager pm = app.getPackageManager();
            if (pm == null) return;
            pm.setComponentEnabledSetting(
                    new ComponentName(app, BootReceiver.class),
                    on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
        } catch (RuntimeException e) {
            Log.d(TAG, "Could not update BootReceiver component state: " + e.getMessage());
        }
    }

    /** True once credential-encrypted storage is unlocked (guards against FBE crashes on LOCKED_BOOT_COMPLETED). */
    static boolean isUserUnlocked(Context context) {
        if (context == null) return false;
        try {
            UserManager um = context.getSystemService(UserManager.class);
            return um == null || um.isUserUnlocked();
        } catch (RuntimeException e) {
            return true;
        }
    }

    // ---- Foreground / background state ----

    static boolean isUiVisible() { return uiVisible; }

    /** Called by {@link BatteryService}: cold boot starts directly in low-power background mode. */
    static synchronized void onServiceStarted() {
        uiVisible = resumedActivities > 0;
    }

    /** Returns true when transitioning from background into foreground. */
    static synchronized boolean onActivityResumed() {
        boolean was = uiVisible;
        resumedActivities++;
        uiVisible = true;
        return !was;
    }

    /** Returns true when transitioning from foreground into background. */
    static synchronized boolean onActivityPaused() {
        boolean was = uiVisible;
        if (resumedActivities > 0) resumedActivities--;
        uiVisible = resumedActivities > 0;
        return was && !uiVisible;
    }

    static synchronized boolean claimWakeNudge(long nowElapsedMs) {
        if (!shouldNudgeWake(lastWakeNudgeElapsedMs, nowElapsedMs)) return false;
        lastWakeNudgeElapsedMs = nowElapsedMs;
        return true;
    }

    static boolean shouldNudgeWake(long lastNudgeElapsedMs, long nowElapsedMs) {
        if (lastNudgeElapsedMs == Long.MIN_VALUE) return true;
        long delta = nowElapsedMs - lastNudgeElapsedMs;
        return delta < 0 || delta >= WAKE_DEBOUNCE_MS;
    }

    static boolean isStreamStaleAfterWake(long lastDataWallMs, long nowWallMs) {
        if (lastDataWallMs <= 0) return false;
        long age = nowWallMs - lastDataWallMs;
        return age < 0 || age > WAKE_STALE_MS;
    }

    // ---- Pure adaptive polling policy ----

    static long nativeCanDelayMs(boolean visible, boolean evccDeliveringData) {
        if (visible) return NATIVE_CAN_FG_MS;
        return evccDeliveringData ? NATIVE_CAN_BG_EVCC_LIVE_MS : NATIVE_CAN_BG_MS;
    }

    static long tcamPollIntervalMs(boolean visible) {
        return visible ? TCAM_POLL_FG_MS : TCAM_POLL_BG_MS;
    }

    static long tcamCatch15sIntervalMs(boolean visible, boolean hasFresh15s, boolean cellsStale) {
        if (visible) {
            return !hasFresh15s ? TCAM_CATCH_RETRY_FG_MS
                    : cellsStale ? TCAM_CATCH_CELL_FG_MS : TCAM_CATCH_REFRESH_FG_MS;
        }
        return !hasFresh15s ? TCAM_CATCH_RETRY_BG_MS : TCAM_CATCH_REFRESH_BG_MS;
    }

    static long dx11PollIntervalMs(boolean visible) {
        return visible ? DX11_POLL_FG_MS : DX11_POLL_BG_MS;
    }

    static long rangeProbeIntervalMs(boolean visible) {
        return visible ? RANGE_PROBE_FG_MS : RANGE_PROBE_BG_MS;
    }

    static long evccFallbackPollSeconds(boolean visible) {
        return visible ? EVCC_FALLBACK_FG_S : EVCC_FALLBACK_BG_S;
    }

    /** ShowTypOfDTESet controls the schematic range-tab label; skip background binder reads. */
    static boolean shouldPollRangeMode(boolean visible) { return visible; }

    /** Per-sensor temperature tiles (S1..S33) are UI-only; logs use scalar Tmax/Tmin/Tavg. */
    static boolean shouldDecodeCellTemps(boolean visible) { return visible; }

    /**
     * Thread-safe duty-cycle gate for high-frequency multiplexed cell-voltage array frames while in background.
     * In foreground, every frame passes; in background, passes until the full pack has been observed once, then
     * opens a {@link #CELL_BG_WINDOW_MS} window every {@link #CELL_BG_CYCLE_MS}.
     */
    static final class CellDecodeGate {
        private long nextWindowAtMs = Long.MIN_VALUE;

        synchronized boolean allow(boolean visible, boolean haveFullPack, long nowMs) {
            if (visible) {
                nextWindowAtMs = Long.MIN_VALUE;
                return true;
            }
            if (!haveFullPack) return true;
            if (nextWindowAtMs == Long.MIN_VALUE) {
                nextWindowAtMs = nowMs + CELL_BG_CYCLE_MS;
                return false;
            }
            if (nowMs < nextWindowAtMs) {
                if (nextWindowAtMs - nowMs > CELL_BG_CYCLE_MS) {
                    nextWindowAtMs = nowMs + CELL_BG_CYCLE_MS;
                }
                return false;
            }
            if (nowMs - nextWindowAtMs < CELL_BG_WINDOW_MS) {
                return true;
            }
            nextWindowAtMs = nowMs + CELL_BG_CYCLE_MS;
            return false;
        }

        synchronized void reset() {
            nextWindowAtMs = Long.MIN_VALUE;
        }
    }

    /** Allowed actions accepted by {@link BootReceiver} (cold boot, STR deep-sleep wake, app update, recovery). */
    static boolean isAllowedWakeAction(String action) {
        if (action == null) return false;
        switch (action) {
            case Intent.ACTION_BOOT_COMPLETED:
            case Intent.ACTION_LOCKED_BOOT_COMPLETED:
            case Intent.ACTION_USER_UNLOCKED:
            case Intent.ACTION_MY_PACKAGE_REPLACED:
            case "android.intent.action.QUICKBOOT_POWERON":
            case "com.htc.intent.action.QUICKBOOT_POWERON":
            case "ecarx.intent.action.STR_WAKEUP":
            case "com.ecarx.power.action.STR_WAKEUP":
            case ACTION_RECOVERY:
                return true;
            default:
                return false;
        }
    }

    // ---- Watchdog & gentle recovery scheduling ----

    /** Ensures the 15-min persisted JobScheduler watchdog is scheduled while keep-alive is enabled. */
    static void scheduleWatchdog(Context context) {
        if (context == null || !isEnabled(context)) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        try {
            JobScheduler js = app.getSystemService(JobScheduler.class);
            if (js == null) return;
            if (js.getPendingJob(JOB_ID_PERIODIC) != null) return;
            JobInfo info = new JobInfo.Builder(JOB_ID_PERIODIC, new ComponentName(app, KeepAliveJobService.class))
                    .setPeriodic(Math.max(WATCHDOG_PERIOD_MS, JobInfo.getMinPeriodMillis()))
                    .setPersisted(true)
                    .build();
            js.schedule(info);
        } catch (RuntimeException e) {
            Log.d(TAG, "Watchdog JobScheduler schedule skipped: " + e.getMessage());
        }
    }

    /** Schedules a gentle one-shot recovery check after task swipe or unexpected service teardown. */
    static void scheduleRecovery(Context context) {
        if (context == null || !isEnabled(context)) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        try {
            JobScheduler js = app.getSystemService(JobScheduler.class);
            if (js != null) {
                JobInfo job = new JobInfo.Builder(JOB_ID_RECOVERY, new ComponentName(app, KeepAliveJobService.class))
                        .setMinimumLatency(RECOVERY_MIN_LATENCY_MS)
                        .setOverrideDeadline(RECOVERY_DEADLINE_MS)
                        .build();
                js.schedule(job);
            }
        } catch (RuntimeException e) {
            Log.d(TAG, "Recovery job schedule skipped: " + e.getMessage());
        }
        try {
            AlarmManager am = app.getSystemService(AlarmManager.class);
            if (am != null) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + ALARM_RECOVERY_DELAY_MS,
                        recoveryPendingIntent(app));
            }
        } catch (RuntimeException e) {
            Log.d(TAG, "Recovery alarm schedule skipped: " + e.getMessage());
        }
    }

    /** Cancels all periodic and one-shot keep-alive jobs/alarms (used when user turns the switch off). */
    static void cancelAll(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        try {
            JobScheduler js = app.getSystemService(JobScheduler.class);
            if (js != null) {
                js.cancel(JOB_ID_PERIODIC);
                js.cancel(JOB_ID_RECOVERY);
            }
        } catch (RuntimeException ignored) { }
        try {
            AlarmManager am = app.getSystemService(AlarmManager.class);
            if (am != null) am.cancel(recoveryPendingIntent(app));
        } catch (RuntimeException ignored) { }
    }

    private static PendingIntent recoveryPendingIntent(Context app) {
        Intent i = new Intent(app, BootReceiver.class).setAction(ACTION_RECOVERY);
        return PendingIntent.getBroadcast(app, ALARM_REQUEST_CODE, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    // ---- Test hooks ----

    static synchronized void setEnabledForTest(boolean on) {
        enabled = on;
        loaded = true;
    }

    static synchronized void setUiVisibleForTest(boolean visible) {
        uiVisible = visible;
        resumedActivities = visible ? 1 : 0;
    }

    static synchronized void resetForTest() {
        enabled = true;
        loaded = false;
        uiVisible = true;
        resumedActivities = 0;
        lastWakeNudgeElapsedMs = Long.MIN_VALUE;
    }
}
