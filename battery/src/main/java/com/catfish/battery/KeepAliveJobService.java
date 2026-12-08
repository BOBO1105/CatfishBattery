package com.catfish.battery;

import android.app.job.JobParameters;
import android.app.job.JobService;

/**
 * Moderate, Doze-aware JobScheduler watchdog (persisted periodic every 15 min + one-shot task-removal
 * recovery). Restarts {@link BatteryService} if the head-unit OS reclaimed it while keep-alive is enabled,
 * or nudges stale sockets after deep sleep (STR). Completes immediately with zero lingering wake lock.
 */
public final class KeepAliveJobService extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        if (!BackgroundMonitor.isUserUnlocked(this)) return false;
        if (!BackgroundMonitor.isEnabled(this)) {
            BackgroundMonitor.cancelAll(this);
            return false;
        }
        if (!BatteryService.isRunning()) {
            BatteryService.start(this);
        } else {
            BatteryDataHub.onSystemWake("job");
        }
        return false;
    }

    @Override public boolean onStopJob(JobParameters params) {
        return false;
    }
}
