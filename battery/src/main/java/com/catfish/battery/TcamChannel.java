package com.catfish.battery;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Dynamic TCAM SSH read-only channel.
 *
 * - Never embeds default credentials anywhere in the application.
 * - Probes 198.18.32.17:22 for an OpenSSH banner on the 198.18.0.0/16 vehicle subnet; on vehicles without TCAM
 *   (e.g. E245 or ordinary devices) {@link #isLinkAvailable()} stays false and the Settings UI hides TCAM entirely.
 * - Once the driver manually enters credentials, maintains ONE long-lived SSH2 session and polls /tmp/*_up RAM
 *   snapshots every 5 s (zero eMMC wear, strictly read-only commands).
 */
final class TcamChannel {
    private static final String TAG = "CFTcamChannel";
    private static final String PREFS = "tcam_ssh_prefs";
    private static final String KEY_HOST = "host";
    private static final String KEY_PORT = "port";
    private static final String KEY_USER = "user";
    private static final String KEY_PASS_ENC = "pass_enc";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_VERIFIED = "verified";
    private static final String KEY_CLEANUP_HANDLED = "cleanup_handled";
    private static final String KEY_LAST_SOH = "last_soh_pct";
    private static final String KEY_LAST_SOH_AT = "last_soh_at_ms";
    private static final long CACHED_SOH_MAX_AGE_MS = 7L * 24L * 3600L * 1000L;
    private static final String KEYSTORE_ALIAS = "catfish_tcam_ssh_v1";

    private static final long POLL_INTERVAL_MS = 5_000L;
    private static final long PROBE_CACHE_MS = 30_000L;
    private static final int SSH_CONNECT_TIMEOUT_MS = 5_000;
    private static final int EXEC_TIMEOUT_MS = 4_000;
    private static final int CATCH_15S_TIMEOUT_MS = 24_000;
    private static final long CATCH_15S_REFRESH_MS = 300_000L;
    private static final long CATCH_15S_CELL_REFRESH_MS = 28_000L;
    private static final long CATCH_15S_RETRY_MS = 10_000L;

    private static final String CMD_SCHEMAS =
            "echo '@@SA'; cat /oemdata/bigdata/AIC_1s 2>/dev/null; echo ''; "
            + "echo '@@SN'; cat /oemdata/bigdata/newenergy_1s 2>/dev/null; echo ''; "
            + "echo '@@SM'; cat /oemdata/bigdata/VMM_1s 2>/dev/null; echo ''; "
            + "echo '@@SM15'; cat /oemdata/bigdata/VMM_15s 2>/dev/null; echo ''; "
            + "echo '@@SN15'; cat /oemdata/bigdata/newenergy_15s 2>/dev/null; echo ''; "
            + "echo '@@SA15'; cat /oemdata/bigdata/AIC_15s 2>/dev/null; echo ''; "
            + "echo '@@END'";

    private static final String CMD_POLL =
            "echo '@@V'; cat /tmp/hvbattVoltage_event_up 2>/dev/null; echo ''; "
            + "echo '@@T'; cat /tmp/hvbattTemp_event_up 2>/dev/null; echo ''; "
            + "echo '@@C'; cat /tmp/hvbattCode_event_up 2>/dev/null; echo ''; "
            + "echo '@@A'; tail -c 1500 /tmp/AIC_1s_up 2>/dev/null; echo ''; "
            + "echo '@@N'; tail -c 9000 /tmp/newenergy_1s_up 2>/dev/null; echo ''; "
            + "echo '@@M'; tail -c 2000 /tmp/VMM_1s_up 2>/dev/null; echo ''; "
            + "echo '@@M15'; tail -c 2600 /tmp/VMM_15s_up 2>/dev/null; echo ''; "
            + "echo '@@N15'; tail -c 3200 /tmp/newenergy_15s_up 2>/dev/null; echo ''; "
            + "echo '@@A15'; tail -c 3200 /tmp/AIC_15s_up 2>/dev/null; echo ''; "
            + "echo '@@END'";

    private static final String CMD_POLL_BG =
            "echo '@@A'; tail -c 1500 /tmp/AIC_1s_up 2>/dev/null; echo ''; "
            + "echo '@@N'; tail -c 9000 /tmp/newenergy_1s_up 2>/dev/null; echo ''; "
            + "echo '@@M'; tail -c 2000 /tmp/VMM_1s_up 2>/dev/null; echo ''; "
            + "echo '@@M15'; tail -c 2600 /tmp/VMM_15s_up 2>/dev/null; echo ''; "
            + "echo '@@N15'; tail -c 3200 /tmp/newenergy_15s_up 2>/dev/null; echo ''; "
            + "echo '@@A15'; tail -c 3200 /tmp/AIC_15s_up 2>/dev/null; echo ''; "
            + "echo '@@END'";

    /**
     * AIC_15s_up (SOH HvBattEgyCdn + HV coolant temps), newenergy_15s_up (BMS energy left/room, SOC window,
     * insulation resistance, cell balancing), and on vehicles like Lynk & Co Z20 also hvbattVoltage_event_up /
     * hvbattTemp_event_up are uploaded and unlinked within milliseconds. Read directly via cat at 10 ms resolution
     * up to 18 s; exit early once both AIC_15s_up and hvbattVoltage_event_up (plus brief grace for newenergy_15s) land.
     */
    private static final String CMD_CATCH_15S =
            "E=$(($(date +%s) + 18)); i=0; A=0; N=0; V=0; T=0; G=0; "
            + "while :; do "
            + "  if [ $A = 0 ]; then X=$(cat /tmp/AIC_15s_up 2>/dev/null); if [ -n \"$X\" ]; then echo '@@A15'; printf '%s\\n' \"$X\"; A=1; fi; fi; "
            + "  if [ $N = 0 ]; then Y=$(cat /tmp/newenergy_15s_up 2>/dev/null); if [ -n \"$Y\" ]; then echo '@@N15'; printf '%s\\n' \"$Y\"; N=1; fi; fi; "
            + "  if [ $V = 0 ]; then Z=$(cat /tmp/hvbattVoltage_event_up 2>/dev/null); if [ -n \"$Z\" ]; then echo '@@V'; printf '%s\\n' \"$Z\"; V=1; fi; fi; "
            + "  if [ $T = 0 ]; then W=$(cat /tmp/hvbattTemp_event_up 2>/dev/null); if [ -n \"$W\" ]; then echo '@@T'; printf '%s\\n' \"$W\"; T=1; fi; fi; "
            + "  [ $A = 1 ] && [ $V = 1 ] && [ $N = 1 ] && break; "
            + "  if [ $A = 1 ] && [ $V = 1 ]; then G=$((G+1)); [ $G -ge 30 ] && break; fi; "
            + "  i=$((i+1)); if [ $((i % 40)) = 0 ] && [ $(date +%s) -ge $E ]; then break; fi; "
            + "  usleep 10000 2>/dev/null || sleep 1; "
            + "done; echo '@@END'";

    enum State {
        PROBING,
        NOT_AVAILABLE,
        AVAILABLE_UNCONFIGURED,
        DISABLED,
        NEEDS_SHELL_PERMISSION,
        CONNECTING,
        CONNECTED,
        AUTH_FAILED,
        ERROR
    }

    static final class Status {
        final State state;
        final boolean enabled;
        final boolean linkDetected;
        final boolean configured;
        final boolean needsNs1Bridge;
        final String host;
        final int port;
        final String username;
        final String banner;
        final String detail;
        final TcamSnapshot latest;

        Status(State state, boolean enabled, boolean linkDetected, boolean configured, boolean needsNs1Bridge,
               String host, int port, String username, String banner, String detail, TcamSnapshot latest) {
            this.state = state;
            this.enabled = enabled;
            this.linkDetected = linkDetected;
            this.configured = configured;
            this.needsNs1Bridge = needsNs1Bridge;
            this.host = host;
            this.port = port;
            this.username = username;
            this.banner = banner;
            this.detail = detail;
            this.latest = latest;
        }
    }

    private static final class MissingShellPermissionException extends Exception {
        MissingShellPermissionException(String msg) { super(msg); }
    }

    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Context appContext;
    private static volatile State state = State.PROBING;
    private static volatile boolean enabled;
    private static volatile boolean verified;
    private static volatile boolean cleanupHandled;
    private static volatile boolean linkDetected;
    private static volatile boolean needsNs1Bridge;
    private static volatile String probeBanner = "";
    private static volatile String detail = "";
    private static volatile long lastProbeAtMs;
    private static volatile String host = TcamProbe.DEFAULT_HOST;
    private static volatile int port = TcamProbe.DEFAULT_PORT;
    private static volatile String username = "";
    private static volatile String password = "";
    private static volatile TcamSnapshot latest;
    private static volatile double cachedSohPct = Double.NaN;
    private static volatile long cachedSohAtMs;

    private static ScheduledExecutorService worker;
    private static ScheduledFuture<?> pollTask;
    private static Session session;
    private static TcamParser.Schemas schemas;
    private static int consecutiveErrors;
    private static volatile boolean catch15sRunning;
    private static volatile long lastCatch15sAtMs;

    private TcamChannel() { }

    static synchronized void init(Context context) {
        if (context == null) return;
        appContext = context.getApplicationContext();
        loadSavedCredentials(appContext);
        ensureWorker();
        probeAsync(false);
    }

    static synchronized void stop() {
        cancelPollLocked();
        closeSessionLocked();
        if (worker != null) {
            worker.shutdownNow();
            worker = null;
        }
        latest = null;
    }

    static void addListener(Runnable r) {
        if (r != null && !LISTENERS.contains(r)) LISTENERS.add(r);
    }

    static void removeListener(Runnable r) {
        LISTENERS.remove(r);
    }

    private static void notifyListeners() {
        for (Runnable r : LISTENERS) {
            try { r.run(); } catch (Throwable ignored) { }
        }
    }

    /** True only when a TCAM SSH link was dynamically detected on this car (or credentials were already saved). */
    static boolean isLinkAvailable() {
        return linkDetected || hasCredentials();
    }

    static boolean hasCredentials() {
        return username != null && !username.isEmpty() && password != null && !password.isEmpty();
    }

    static boolean isEnabled() {
        return enabled;
    }

    /**
     * True when the driver has TCAM enabled AND a connection has succeeded (now or in a prior session).
     * Used as the strict boundary isolating TCAM storage/calculations from non-TCAM data.
     */
    static boolean isActive() {
        return enabled && hasCredentials() && (state == State.CONNECTED || verified);
    }

    static boolean isConnected() {
        return enabled && state == State.CONNECTED && latest != null && latest.isFresh(System.currentTimeMillis());
    }

    static TcamSnapshot latestFresh() {
        if (!enabled) return null;
        TcamSnapshot s = latest;
        return s != null && s.hasAny() && s.isFresh(System.currentTimeMillis()) ? s : null;
    }

    static boolean isCleanupPromptNeeded() {
        return isActive() && state == State.CONNECTED && !cleanupHandled;
    }

    static synchronized void markCleanupPromptHandled(Context context) {
        if (context != null) appContext = context.getApplicationContext();
        cleanupHandled = true;
        if (appContext != null) {
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_CLEANUP_HANDLED, true)
                    .apply();
        }
    }

    static Status status() {
        String activeHost = needsNs1Bridge ? TcamProbe.NS1_BRIDGE_HOST : host;
        int activePort = needsNs1Bridge ? TcamProbe.NS1_BRIDGE_PORT : port;
        return new Status(state, enabled, linkDetected, hasCredentials(), needsNs1Bridge, activeHost, activePort,
                username, probeBanner, detail, enabled ? latest : null);
    }

    /** Wakes an ns1-isolated TCAM connection automatically once EVCC Open API grants shell.exec permission. */
    static synchronized void onEvccPermissionsChanged() {
        if (!enabled || !hasCredentials()) return;
        if ((state == State.NEEDS_SHELL_PERMISSION || state == State.ERROR) && EvccApiChannel.hasShellPermission()) {
            ensureWorker();
            consecutiveErrors = 0;
            state = State.CONNECTING;
            detail = "";
            notifyListeners();
            startPollingLocked(0);
        }
    }

    /** Test hook: reset in-memory TCAM channel state between pure-JVM unit tests. */
    static synchronized void resetForTest() {
        cancelPollLocked();
        closeSessionLocked();
        enabled = false;
        verified = false;
        cleanupHandled = false;
        linkDetected = false;
        username = "";
        password = "";
        latest = null;
        cachedSohPct = Double.NaN;
        cachedSohAtMs = 0L;
        state = State.NOT_AVAILABLE;
        detail = "";
    }

    /** Test hook: simulate active/inactive TCAM state in pure-JVM tests. */
    static synchronized void setActiveForTest(boolean on, TcamSnapshot snap) {
        enabled = on;
        verified = on;
        linkDetected = on;
        username = on ? "test" : "";
        password = on ? "test" : "";
        latest = on ? snap : null;
        state = on ? State.CONNECTED : State.DISABLED;
    }

    /** Enables or disables the TCAM SSH channel without deleting saved credentials. */
    static synchronized void setEnabled(Context context, boolean on) {
        if (context != null) appContext = context.getApplicationContext();
        boolean wasActive = isActive();
        enabled = on;
        if (appContext != null) {
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_ENABLED, on)
                    .apply();
        }
        if (!on) {
            cancelPollLocked();
            closeSessionLocked();
            latest = null;
            consecutiveErrors = 0;
            state = State.DISABLED;
            detail = "";
            if (wasActive != isActive()) BatteryDataHub.onTcamModeChanged(appContext);
            notifyListeners();
            return;
        }
        ensureWorker();
        if (hasCredentials()) {
            consecutiveErrors = 0;
            schemas = null;
            lastCatch15sAtMs = 0L;
            state = State.CONNECTING;
            detail = "";
            if (wasActive != isActive()) BatteryDataHub.onTcamModeChanged(appContext);
            notifyListeners();
            startPollingLocked(0);
        } else {
            state = linkDetected ? State.AVAILABLE_UNCONFIGURED : State.PROBING;
            detail = linkDetected ? probeBanner : "";
            notifyListeners();
            if (!linkDetected) probeAsync(true);
        }
    }

    /** Triggers an asynchronous zero-auth TCAM SSH banner probe. */
    static synchronized void probeAsync(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && lastProbeAtMs > 0 && (now - lastProbeAtMs) < PROBE_CACHE_MS) {
            if (linkDetected && enabled && hasCredentials() && pollTask == null) startPollingLocked(0);
            return;
        }
        ensureWorker();
        if (!hasCredentials() && state != State.DISABLED) state = State.PROBING;
        final String targetHost = host;
        final int targetPort = port;
        worker.execute(() -> runProbe(targetHost, targetPort));
    }

    /** Saves user-entered credentials (encrypted locally) and immediately enables + connects + probes TCAM telemetry. */
    static synchronized void connectWithCredentials(Context context, String user, String pass) {
        if (context != null) appContext = context.getApplicationContext();
        String u = user == null ? "" : user.trim();
        String p = pass == null ? "" : pass;
        boolean wasActive = isActive();
        username = u;
        password = p;
        enabled = !u.isEmpty() && !p.isEmpty();
        saveCredentials(appContext, host, port, u, p, enabled);
        consecutiveErrors = 0;
        if (!hasCredentials()) {
            cancelPollLocked();
            closeSessionLocked();
            latest = null;
            state = linkDetected ? State.AVAILABLE_UNCONFIGURED : State.NOT_AVAILABLE;
            detail = "";
            if (wasActive != isActive()) BatteryDataHub.onTcamModeChanged(appContext);
            notifyListeners();
            return;
        }
        ensureWorker();
        cancelPollLocked();
        closeSessionLocked();
        schemas = null;
        lastCatch15sAtMs = 0L;
        state = State.CONNECTING;
        detail = "";
        if (wasActive != isActive()) BatteryDataHub.onTcamModeChanged(appContext);
        notifyListeners();
        startPollingLocked(0);
    }

    /** Disconnects the SSH session and clears saved credentials. */
    static synchronized void disconnectAndClear(Context context) {
        if (context != null) appContext = context.getApplicationContext();
        boolean wasActive = isActive();
        cancelPollLocked();
        closeSessionLocked();
        enabled = false;
        verified = false;
        cleanupHandled = false;
        username = "";
        password = "";
        schemas = null;
        latest = null;
        cachedSohPct = Double.NaN;
        cachedSohAtMs = 0L;
        lastCatch15sAtMs = 0L;
        consecutiveErrors = 0;
        clearSavedCredentials(appContext);
        state = linkDetected ? State.AVAILABLE_UNCONFIGURED : State.NOT_AVAILABLE;
        detail = "";
        if (wasActive != isActive()) BatteryDataHub.onTcamModeChanged(appContext);
        notifyListeners();
    }

    private static void runProbe(String targetHost, int targetPort) {
        TcamProbe.Result res = TcamProbe.probe(targetHost, targetPort);
        synchronized (TcamChannel.class) {
            lastProbeAtMs = System.currentTimeMillis();
            linkDetected = res.detected;
            needsNs1Bridge = res.needsNs1Bridge;
            probeBanner = res.banner;
            if (!res.detected) {
                if (!hasCredentials()) {
                    state = State.NOT_AVAILABLE;
                    detail = res.detail;
                } else if (!enabled) {
                    state = State.DISABLED;
                    detail = "";
                } else if (state == State.PROBING) {
                    state = State.ERROR;
                    detail = res.detail;
                }
            } else {
                if (hasCredentials()) {
                    if (!enabled) {
                        state = State.DISABLED;
                        detail = "";
                    } else {
                        if (state != State.CONNECTED && state != State.CONNECTING) {
                            state = State.CONNECTING;
                            detail = "";
                        }
                        if (pollTask == null) startPollingLocked(0);
                    }
                } else {
                    state = State.AVAILABLE_UNCONFIGURED;
                    detail = res.banner;
                }
            }
        }
        notifyListeners();
    }

    private static void ensureWorker() {
        if (worker == null || worker.isShutdown()) {
            worker = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "CFTcamSsh");
                t.setDaemon(true);
                return t;
            });
        }
    }

    private static void startPollingLocked(long initialDelayMs) {
        cancelPollLocked();
        if (worker == null || worker.isShutdown() || !enabled || !hasCredentials()) return;
        pollTask = worker.schedule(TcamChannel::pollOnce, Math.max(0L, initialDelayMs), TimeUnit.MILLISECONDS);
    }

    /** Reschedules SSH polling immediately on foreground resume, or relaxes cadence in background. */
    static void onForegroundChanged(boolean visible) {
        synchronized (TcamChannel.class) {
            if (!enabled || !hasCredentials() || state == State.AUTH_FAILED || state == State.NEEDS_SHELL_PERMISSION) return;
            if (worker == null || worker.isShutdown()) return;
            if (visible) {
                startPollingLocked(0L);
            } else {
                startPollingLocked(BackgroundMonitor.tcamPollIntervalMs(false));
            }
        }
    }

    /** Gently resets a stale/half-open TCAM SSH session after head-unit deep sleep (STR). */
    static void onSystemWake() {
        synchronized (TcamChannel.class) {
            if (!enabled || !hasCredentials() || state == State.AUTH_FAILED || state == State.NEEDS_SHELL_PERMISSION) return;
            if (worker == null || worker.isShutdown()) return;
            long now = System.currentTimeMillis();
            boolean stale = latest != null && BackgroundMonitor.isStreamStaleAfterWake(latest.timestampMs, now);
            if (stale || state == State.ERROR || session == null || !session.isConnected()) {
                closeSessionLocked();
                consecutiveErrors = 0;
                startPollingLocked(500L);
            }
        }
    }

    private static void cancelPollLocked() {
        if (pollTask != null) {
            pollTask.cancel(false);
            pollTask = null;
        }
    }

    private static void pollOnce() {
        if (!enabled || !hasCredentials()) return;
        boolean keepPolling = true;
        try {
            // Simple backoff after repeated connection failures so we never spam SYN_FLOOD (5/s limit on TCAM).
            long cadenceMs = BackgroundMonitor.tcamPollIntervalMs(BackgroundMonitor.isUiVisible());
            if (consecutiveErrors > 0) {
                int skip = Math.min(6, consecutiveErrors);
                if ((System.currentTimeMillis() / Math.max(1L, cadenceMs)) % skip != 0) return;
            }
            Session s = ensureSession();
            if (schemas == null || !schemas.hasAny()) {
                String schemaOut = execReadOnly(s, CMD_SCHEMAS);
                schemas = TcamParser.parseSchemasOutput(schemaOut);
            }
            boolean fg = BackgroundMonitor.isUiVisible();
            TcamSnapshot prevSnap = latest;
            String cmd = (fg || prevSnap == null || prevSnap.cellCount() == 0) ? CMD_POLL : CMD_POLL_BG;
            String pollOut = execReadOnly(s, cmd);
            long now = System.currentTimeMillis();
            TcamSnapshot parsed = TcamParser.parsePollOutput(pollOut, schemas, now);
            if (parsed.hasAny()) {
                TcamSnapshot merged;
                boolean newlyVerified = false;
                synchronized (TcamChannel.class) {
                    if (!enabled) return;
                    merged = parsed.mergeSlowFrom(latest);
                    if (!Double.isFinite(merged.sohPct) && Double.isFinite(cachedSohPct)
                            && cachedSohAtMs > 0 && (now - cachedSohAtMs) <= CACHED_SOH_MAX_AGE_MS) {
                        TcamSnapshot.Builder b = new TcamSnapshot.Builder(now);
                        b.sohPct = cachedSohPct;
                        merged = merged.mergeSlowFrom(b.build());
                    }
                    latest = merged;
                    linkDetected = true;
                    consecutiveErrors = 0;
                    state = State.CONNECTED;
                    detail = "";
                    if (!verified) {
                        verified = true;
                        newlyVerified = true;
                    }
                }
                if (newlyVerified) {
                    saveVerified(appContext, true);
                    BatteryDataHub.onTcamModeChanged(appContext);
                }
                boolean liveSoh = Double.isFinite(parsed.sohPct);
                boolean liveEnergy = Double.isFinite(parsed.energyLeftWh) && Double.isFinite(parsed.energyRoomWh);
                if (liveSoh) saveCachedSoh(appContext, parsed.sohPct, now);
                if (merged.cellVoltagesMv != null) VehicleProfile.observeCellVoltages(merged.cellVoltagesMv);
                if (Double.isFinite(merged.cellMaxV())) VehicleProfile.observeCellMax(merged.cellMaxV());
                if (liveSoh || liveEnergy) BatteryDataHub.onTcamTelemetry(merged, true);
                maybeStartCatch15s(s, merged, now);
                notifyListeners();
            } else {
                consecutiveErrors++;
                if (state != State.CONNECTED) {
                    state = State.ERROR;
                    detail = "No telemetry files found in TCAM /tmp";
                    notifyListeners();
                }
            }
        } catch (MissingShellPermissionException e) {
            keepPolling = false;
            synchronized (TcamChannel.class) {
                closeSessionLocked();
                cancelPollLocked();
                state = State.NEEDS_SHELL_PERMISSION;
                detail = e.getMessage() == null ? "Needs EVCC All permissions (Shell)" : e.getMessage();
            }
            notifyListeners();
        } catch (JSchException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            boolean authFail = msg.toLowerCase(java.util.Locale.US).contains("auth fail")
                    || msg.toLowerCase(java.util.Locale.US).contains("auth cancel");
            if (authFail) keepPolling = false;
            synchronized (TcamChannel.class) {
                closeSessionLocked();
                schemas = null;
                if (authFail) {
                    cancelPollLocked();
                    state = State.AUTH_FAILED;
                    detail = "Authentication failed";
                } else {
                    consecutiveErrors++;
                    state = State.ERROR;
                    detail = msg.isEmpty() ? e.getClass().getSimpleName() : msg;
                }
            }
            notifyListeners();
        } catch (Exception e) {
            Log.w(TAG, "TCAM SSH poll failed", e);
            synchronized (TcamChannel.class) {
                closeSessionLocked();
                consecutiveErrors++;
                state = State.ERROR;
                detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            notifyListeners();
        } finally {
            if (keepPolling) {
                synchronized (TcamChannel.class) {
                    if (enabled && hasCredentials() && state != State.AUTH_FAILED && state != State.NEEDS_SHELL_PERMISSION) {
                        startPollingLocked(BackgroundMonitor.tcamPollIntervalMs(BackgroundMonitor.isUiVisible()));
                    }
                }
            }
        }
    }

    private static Session ensureSession() throws Exception {
        synchronized (TcamChannel.class) {
            if (session != null && session.isConnected()) return session;
        }
        // If user enabled/connected TCAM on an ns1-isolated vehicle (e.g. Lynk & Co Z20), detect and open the local
        // DNAT bridge on demand (Option 1: never opens firewall rules unless TCAM is explicitly enabled).
        if (!needsNs1Bridge && TcamProbe.hasNs1TcamInterface() && !TcamProbe.probeDirect(host, port).detected) {
            needsNs1Bridge = true;
        }
        String targetHost = host;
        int targetPort = port;
        if (needsNs1Bridge) {
            targetHost = TcamProbe.NS1_BRIDGE_HOST;
            targetPort = TcamProbe.NS1_BRIDGE_PORT;
            if (!TcamProbe.probeDirect(targetHost, targetPort).detected) {
                if (!EvccApiChannel.hasShellPermission()) {
                    throw new MissingShellPermissionException("Needs EVCC All permissions (Shell) to open TCAM ns1 bridge");
                }
                EvccApiProtocol.ShellResult res = EvccApiChannel.openTcamNs1BridgeSync(6_000L);
                Log.i(TAG, "TCAM ns1 bridge exec: status=" + res.status + " exit=" + res.exitCode + " err=" + res.stderr);
                if (!res.isOk()) {
                    if (EvccApiProtocol.Status.PERMISSION_DENIED.equals(res.status)) {
                        throw new MissingShellPermissionException("EVCC Shell permission denied");
                    }
                    throw new java.io.IOException("Failed to open TCAM ns1 bridge (" + res.status + ", exit=" + res.exitCode + ")");
                }
            }
        }
        JSch jsch = new JSch();
        Session s = jsch.getSession(username, targetHost, targetPort);
        s.setPassword(password);
        s.setConfig("StrictHostKeyChecking", "no");
        s.setConfig("PreferredAuthentications", "password,keyboard-interactive");
        s.setServerAliveInterval(15_000);
        s.setServerAliveCountMax(2);
        s.connect(SSH_CONNECT_TIMEOUT_MS);
        synchronized (TcamChannel.class) {
            closeSessionLocked();
            session = s;
        }
        return s;
    }

    private static void maybeStartCatch15s(Session s, TcamSnapshot cur, long nowMs) {
        if (catch15sRunning || s == null || !s.isConnected() || schemas == null) return;
        boolean hasFresh15s = cur != null && Double.isFinite(cur.hvCoolantInC) && Double.isFinite(cur.sohPct);
        boolean cellsStale = cur == null || cur.cellCount() == 0
                || (cur.cellsAtMs > 0 && (nowMs - cur.cellsAtMs) > CATCH_15S_CELL_REFRESH_MS);
        long interval = BackgroundMonitor.tcamCatch15sIntervalMs(BackgroundMonitor.isUiVisible(), hasFresh15s, cellsStale);
        if (lastCatch15sAtMs > 0 && (nowMs - lastCatch15sAtMs) < interval) return;
        catch15sRunning = true;
        lastCatch15sAtMs = nowMs;
        final TcamParser.Schemas activeSchemas = schemas;
        Thread t = new Thread(() -> {
            try {
                String out = execReadOnly(s, CMD_CATCH_15S, CATCH_15S_TIMEOUT_MS);
                long ts = System.currentTimeMillis();
                TcamSnapshot caught = TcamParser.parsePollOutput(out, activeSchemas, ts);
                Log.i(TAG, "TCAM 15s catch done: len=" + out.length()
                        + " cells=" + caught.cellCount() + " temps=" + caught.tempSensorCount()
                        + " soh=" + caught.sohPct + " coolIn=" + caught.hvCoolantInC
                        + " eLeft=" + caught.energyLeftWh + " isoR=" + caught.hvIsoRKohm);
                if (caught.hasAny()) {
                    TcamSnapshot updated;
                    synchronized (TcamChannel.class) {
                        if (!enabled) return;
                        TcamSnapshot base = latest;
                        updated = base != null ? base.mergeSlowFrom(caught) : caught;
                        latest = updated;
                    }
                    if (Double.isFinite(caught.sohPct)) saveCachedSoh(appContext, caught.sohPct, ts);
                    if (caught.cellVoltagesMv != null) VehicleProfile.observeCellVoltages(caught.cellVoltagesMv);
                    if (Double.isFinite(caught.cellMaxV())) VehicleProfile.observeCellMax(caught.cellMaxV());
                    BatteryDataHub.onTcamTelemetry(updated, true);
                    notifyListeners();
                }
            } catch (Exception e) {
                Log.w(TAG, "TCAM 15s transient catch failed", e);
            } finally {
                catch15sRunning = false;
            }
        }, "CFTcam15s");
        t.setDaemon(true);
        t.start();
    }

    private static String execReadOnly(Session s, String command) throws Exception {
        return execReadOnly(s, command, EXEC_TIMEOUT_MS);
    }

    private static String execReadOnly(Session s, String command, int timeoutMs) throws Exception {
        ChannelExec ch = (ChannelExec) s.openChannel("exec");
        ch.setCommand(command);
        ch.setInputStream(null);
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        InputStream in = ch.getInputStream();
        ch.connect(Math.min(timeoutMs, SSH_CONNECT_TIMEOUT_MS));
        byte[] buf = new byte[4096];
        long deadline = System.currentTimeMillis() + timeoutMs;
        try {
            while (System.currentTimeMillis() < deadline) {
                while (in.available() > 0) {
                    int n = in.read(buf);
                    if (n < 0) break;
                    out.write(buf, 0, n);
                }
                if (ch.isClosed()) {
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    break;
                }
                Thread.sleep(25);
            }
        } finally {
            ch.disconnect();
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void closeSessionLocked() {
        if (session != null) {
            try { session.disconnect(); } catch (Exception ignored) { }
            session = null;
        }
    }

    // ---- Private encrypted credential persistence (Android Keystore AES-GCM) ----

    private static void loadSavedCredentials(Context app) {
        if (app == null) return;
        SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        host = sp.getString(KEY_HOST, TcamProbe.DEFAULT_HOST);
        port = sp.getInt(KEY_PORT, TcamProbe.DEFAULT_PORT);
        username = sp.getString(KEY_USER, "");
        String enc = sp.getString(KEY_PASS_ENC, "");
        password = enc.isEmpty() ? "" : decryptPassword(enc);
        boolean hasCred = !username.isEmpty() && !password.isEmpty();
        enabled = sp.getBoolean(KEY_ENABLED, hasCred);
        verified = sp.getBoolean(KEY_VERIFIED, false);
        cleanupHandled = sp.getBoolean(KEY_CLEANUP_HANDLED, false);
        if (!enabled && hasCred) state = State.DISABLED;
        float sohF = sp.getFloat(KEY_LAST_SOH, Float.NaN);
        cachedSohPct = Float.isFinite(sohF) && sohF > 0 && sohF <= 100 ? sohF : Double.NaN;
        cachedSohAtMs = sp.getLong(KEY_LAST_SOH_AT, 0L);
    }

    private static void saveVerified(Context app, boolean isVerified) {
        if (app == null) return;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_VERIFIED, isVerified)
                .apply();
    }

    private static void saveCachedSoh(Context app, double soh, long atMs) {
        if (!Double.isFinite(soh) || soh <= 0 || soh > 100) return;
        boolean changed = !Double.isFinite(cachedSohPct) || Math.abs(cachedSohPct - soh) >= 0.05
                || (atMs - cachedSohAtMs) >= 3600_000L;
        cachedSohPct = soh;
        cachedSohAtMs = atMs;
        if (!changed || app == null) return;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putFloat(KEY_LAST_SOH, (float) soh)
                .putLong(KEY_LAST_SOH_AT, atMs)
                .apply();
    }

    private static void saveCredentials(Context app, String h, int p, String u, String pass, boolean on) {
        if (app == null) return;
        SharedPreferences.Editor ed = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        ed.putString(KEY_HOST, h);
        ed.putInt(KEY_PORT, p);
        ed.putString(KEY_USER, u);
        ed.putString(KEY_PASS_ENC, pass.isEmpty() ? "" : encryptPassword(pass));
        ed.putBoolean(KEY_ENABLED, on);
        ed.apply();
    }

    private static void clearSavedCredentials(Context app) {
        if (app == null) return;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_USER)
                .remove(KEY_PASS_ENC)
                .putBoolean(KEY_ENABLED, false)
                .remove(KEY_VERIFIED)
                .remove(KEY_CLEANUP_HANDLED)
                .remove(KEY_LAST_SOH)
                .remove(KEY_LAST_SOH_AT)
                .apply();
    }

    private static SecretKey keystoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEYSTORE_ALIAS)) {
            return (SecretKey) ks.getKey(KEYSTORE_ALIAS, null);
        }
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return gen.generateKey();
    }

    private static String encryptPassword(String plain) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keystoreKey());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[1 + iv.length + ct.length];
            combined[0] = (byte) iv.length;
            System.arraycopy(iv, 0, combined, 1, iv.length);
            System.arraycopy(ct, 0, combined, 1 + iv.length, ct.length);
            return "ks1:" + Base64.encodeToString(combined, Base64.NO_WRAP);
        } catch (Exception e) {
            return "b64:" + Base64.encodeToString(plain.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }
    }

    private static String decryptPassword(String stored) {
        try {
            if (stored.startsWith("ks1:")) {
                byte[] combined = Base64.decode(stored.substring(4), Base64.NO_WRAP);
                int ivLen = combined[0] & 0xFF;
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), new GCMParameterSpec(128, combined, 1, ivLen));
                byte[] pt = cipher.doFinal(combined, 1 + ivLen, combined.length - 1 - ivLen);
                return new String(pt, StandardCharsets.UTF_8);
            }
            if (stored.startsWith("b64:")) {
                return new String(Base64.decode(stored.substring(4), Base64.NO_WRAP), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) { }
        return "";
    }
}
