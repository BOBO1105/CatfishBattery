package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Intent;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Pure-JVM tests for keep-alive policy defaults, foreground/background cadence, cell-array gating, and wake rules. */
public class BackgroundMonitorTest {
    @Before @After
    public void reset() {
        BackgroundMonitor.resetForTest();
    }

    @Test
    public void defaultStateAndForegroundTransitions() {
        assertTrue("auto-start & keep-alive defaults to enabled", BackgroundMonitor.isEnabled());
        assertTrue("unit tests default to visible UI", BackgroundMonitor.isUiVisible());

        // Cold boot into BatteryService (zero resumed activities) starts directly in background mode.
        BackgroundMonitor.onServiceStarted();
        assertFalse(BackgroundMonitor.isUiVisible());

        // Opening the Activity transitions background -> foreground once.
        assertTrue(BackgroundMonitor.onActivityResumed());
        assertTrue(BackgroundMonitor.isUiVisible());
        // Second resume (e.g. overlapping transition) stays foreground without duplicate edge.
        assertFalse(BackgroundMonitor.onActivityResumed());
        assertTrue(BackgroundMonitor.isUiVisible());

        // First pause still has 1 resumed activity; second pause returns to background.
        assertFalse(BackgroundMonitor.onActivityPaused());
        assertTrue(BackgroundMonitor.isUiVisible());
        assertTrue(BackgroundMonitor.onActivityPaused());
        assertFalse(BackgroundMonitor.isUiVisible());

        // Extra pause never goes negative.
        assertFalse(BackgroundMonitor.onActivityPaused());
        assertFalse(BackgroundMonitor.isUiVisible());
    }

    @Test
    public void adaptivePollingCadencesRelaxInBackgroundWithoutDroppingFreshness() {
        // Native CAN: 600 ms foreground; 2500 ms background (< FRESH_MS 3500 ms); 15 s when EVCC already delivers.
        assertEquals(600L, BackgroundMonitor.nativeCanDelayMs(true, false));
        assertEquals(600L, BackgroundMonitor.nativeCanDelayMs(true, true));
        long bgCan = BackgroundMonitor.nativeCanDelayMs(false, false);
        assertEquals(2_500L, bgCan);
        assertTrue("background native CAN must stay under FRESH_MS", bgCan < NativeCanSignals.FRESH_MS);
        assertEquals(15_000L, BackgroundMonitor.nativeCanDelayMs(false, true));

        // TCAM SSH poll: 5 s foreground -> 15 s background.
        assertEquals(5_000L, BackgroundMonitor.tcamPollIntervalMs(true));
        assertEquals(15_000L, BackgroundMonitor.tcamPollIntervalMs(false));

        // TCAM 15s catch: foreground runs 28 s cell refresh; background skips 28 s busy-loop (10 min refresh).
        assertEquals(10_000L, BackgroundMonitor.tcamCatch15sIntervalMs(true, false, true));
        assertEquals(28_000L, BackgroundMonitor.tcamCatch15sIntervalMs(true, true, true));
        assertEquals(300_000L, BackgroundMonitor.tcamCatch15sIntervalMs(true, true, false));
        assertEquals(30_000L, BackgroundMonitor.tcamCatch15sIntervalMs(false, false, true));
        assertEquals(600_000L, BackgroundMonitor.tcamCatch15sIntervalMs(false, true, true));
        assertEquals(600_000L, BackgroundMonitor.tcamCatch15sIntervalMs(false, true, false));

        // DX11 VHAL poll, E245 range probe, and EVCC read-fallback poll slow down cleanly in background.
        assertEquals(5_000L, BackgroundMonitor.dx11PollIntervalMs(true));
        assertEquals(15_000L, BackgroundMonitor.dx11PollIntervalMs(false));
        assertEquals(20_000L, BackgroundMonitor.rangeProbeIntervalMs(true));
        assertEquals(60_000L, BackgroundMonitor.rangeProbeIntervalMs(false));
        assertEquals(10L, BackgroundMonitor.evccFallbackPollSeconds(true));
        assertEquals(20L, BackgroundMonitor.evccFallbackPollSeconds(false));

        // UI-only signals skipped in background.
        assertTrue(BackgroundMonitor.shouldPollRangeMode(true));
        assertFalse(BackgroundMonitor.shouldPollRangeMode(false));
        assertTrue(BackgroundMonitor.shouldDecodeCellTemps(true));
        assertFalse(BackgroundMonitor.shouldDecodeCellTemps(false));
    }

    @Test
    public void cellDecodeGateAllowsInitialLearnThenDutyCyclesInBackground() {
        BackgroundMonitor.CellDecodeGate gate = new BackgroundMonitor.CellDecodeGate();
        long t = 1_000_000L;

        // Foreground always passes.
        assertTrue(gate.allow(true, true, t));

        // Background passes while pack has not yet been fully observed once.
        assertTrue(gate.allow(false, false, t));
        assertTrue(gate.allow(false, false, t + 5_000L));

        // Once full pack is seen in background, sleeps for CELL_BG_CYCLE_MS (120 s).
        assertFalse(gate.allow(false, true, t + 10_000L));
        assertFalse(gate.allow(false, true, t + 11_000L));
        assertFalse(gate.allow(false, true, t + 129_999L));

        // At +120 s, opens a 15 s collection window.
        assertTrue(gate.allow(false, true, t + 130_000L));
        assertTrue(gate.allow(false, true, t + 144_999L));

        // After 15 s window ends, sleeps another 120 s.
        assertFalse(gate.allow(false, true, t + 145_000L));
        assertFalse(gate.allow(false, true, t + 264_999L));
        assertTrue(gate.allow(false, true, t + 265_000L));

        // Returning to foreground clears the gate immediately.
        assertTrue(gate.allow(true, true, t + 266_000L));
        assertFalse(gate.allow(false, true, t + 267_000L));

        // Backward clock jump stays safely bounded.
        assertFalse(gate.allow(false, true, 5_000L));
        assertTrue(gate.allow(false, true, 5_000L + BackgroundMonitor.CELL_BG_CYCLE_MS));
    }

    @Test
    public void wakeDebounceStalenessAndActionAllowlist() {
        assertTrue(BackgroundMonitor.claimWakeNudge(10_000L));
        assertFalse(BackgroundMonitor.claimWakeNudge(10_000L + BackgroundMonitor.WAKE_DEBOUNCE_MS - 1));
        assertTrue(BackgroundMonitor.claimWakeNudge(10_000L + BackgroundMonitor.WAKE_DEBOUNCE_MS));

        assertFalse(BackgroundMonitor.isStreamStaleAfterWake(0L, 100_000L));
        assertFalse(BackgroundMonitor.isStreamStaleAfterWake(100_000L, 120_000L));
        assertTrue(BackgroundMonitor.isStreamStaleAfterWake(100_000L, 146_000L));
        assertTrue("backward wall-clock jump treated as stale", BackgroundMonitor.isStreamStaleAfterWake(100_000L, 90_000L));

        assertTrue(BackgroundMonitor.isAllowedWakeAction(Intent.ACTION_BOOT_COMPLETED));
        assertTrue(BackgroundMonitor.isAllowedWakeAction(Intent.ACTION_LOCKED_BOOT_COMPLETED));
        assertTrue(BackgroundMonitor.isAllowedWakeAction(Intent.ACTION_USER_UNLOCKED));
        assertTrue(BackgroundMonitor.isAllowedWakeAction(Intent.ACTION_MY_PACKAGE_REPLACED));
        assertTrue(BackgroundMonitor.isAllowedWakeAction("android.intent.action.QUICKBOOT_POWERON"));
        assertTrue(BackgroundMonitor.isAllowedWakeAction("ecarx.intent.action.STR_WAKEUP"));
        assertTrue(BackgroundMonitor.isAllowedWakeAction("com.ecarx.power.action.STR_WAKEUP"));
        assertTrue(BackgroundMonitor.isAllowedWakeAction(BackgroundMonitor.ACTION_RECOVERY));
        assertFalse(BackgroundMonitor.isAllowedWakeAction(null));
        assertFalse(BackgroundMonitor.isAllowedWakeAction("com.example.RANDOM"));
    }

    @Test
    public void setEnabledForTestFlipsToggle() {
        BackgroundMonitor.setEnabledForTest(false);
        assertFalse(BackgroundMonitor.isEnabled());
        BackgroundMonitor.setEnabledForTest(true);
        assertTrue(BackgroundMonitor.isEnabled());
    }
}
