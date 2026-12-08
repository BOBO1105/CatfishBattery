package com.catfish.battery;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts lightweight background logging after cold boot, STR deep-sleep wake, app update, or
 * gentle keep-alive recovery when the user's "Auto-start & keep alive" switch is enabled.
 * Direct-boot safe: waits for credential-encrypted storage unlock before launching the hub.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (!BackgroundMonitor.isAllowedWakeAction(action)) return;
        if (!BackgroundMonitor.isEnabled(context)) {
            BackgroundMonitor.cancelAll(context);
            return;
        }
        if (!BackgroundMonitor.isUserUnlocked(context)) return;
        BackgroundMonitor.scheduleWatchdog(context);
        if (BatteryService.isRunning()) {
            BatteryDataHub.onSystemWake(action);
        } else {
            BatteryService.start(context);
        }
    }
}
