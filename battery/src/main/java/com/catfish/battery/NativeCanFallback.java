package com.catfish.battery;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;
import java.util.function.Supplier;

/** A bounded subscribe-only fallback, independent of EVCC availability or authorization.
 * Its decoder is selected by an audited vehicle/firmware capability, never by a missing property alone.
 */
final class NativeCanFallback implements AutoCloseable {
    private static volatile NativeCanFallback active;
    private final NativeCanSignals.Cache cache;
    private final VehicleProfile.Model model = VehicleProfile.model();
    private final VehicleProfile.Route route = VehicleProfile.route();
    private final LongFunction<CanSpiDecoder.Snapshot> fetch;
    private ScheduledExecutorService worker;
    private java.util.concurrent.ScheduledFuture<?> nextPoll;
    private boolean closed;
    private volatile String reason = "CAN awaiting data";
    private volatile long receivedAt;
    private long lastSnapshotTs;

    NativeCanFallback(String product, String buildId, Supplier<CanSpiDecoder.Snapshot> fetch) {
        this(product, buildId, afterTs -> fetch.get());
    }

    NativeCanFallback(String product, String buildId, LongFunction<CanSpiDecoder.Snapshot> fetch) {
        this.fetch = fetch;
        cache = new NativeCanSignals.Cache(entries());
        NativeCanFallback previous = active;
        if (previous != null) previous.close();
        active = this;
        PackEnergy.clearNative();
        boolean verified = VehicleProfile.usesE245CanLayout()
                || (VehicleProfile.usesL6CanLayout() && L6CanSignals.supportsFirmware(product, buildId))
                || (VehicleProfile.usesP145CanLayout() && P145CanSignals.supportsFirmware(product, buildId));
        if (!verified) {
            reason = "CAN firmware not verified";
            return;
        }
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "CatfishNativeCAN"); t.setDaemon(true); return t;
        });
        scheduleNextLocked(0L);
    }

    private void scheduleNextLocked(long delayMs) {
        if (closed || worker == null || worker.isShutdown()) return;
        if (nextPoll != null) nextPoll.cancel(false);
        nextPoll = worker.schedule(this::poll, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
    }

    private static boolean evccCoversNativeCan(long now) {
        if (!EvccApiChannel.useEvcc() || !EvccApiChannel.isConnected()) return false;
        return VehicleProfile.usesE245CanLayout() && EvccApiChannel.bmsEnergyReading(now) != null;
    }

    /** Wakes the worker promptly when returning to foreground or after a system STR wake. */
    static void onForegroundChanged(boolean visible) {
        NativeCanFallback owner = active;
        if (owner == null) return;
        synchronized (owner) {
            if (owner.closed || active != owner || owner.worker == null || owner.worker.isShutdown()) return;
            if (visible) owner.scheduleNextLocked(0L);
        }
    }

    private static java.util.Map<Integer, NativeCanSignals.Entry> entries() {
        if (VehicleProfile.usesL6CanLayout()) return L6CanSignals.ENTRIES;
        if (VehicleProfile.usesP145CanLayout()) return P145CanSignals.ENTRIES;
        return VehicleProfile.usesE245CanLayout() ? E245CanSignals.entries(VehicleProfile.totDistanceInZcu2Frame3F())
                : java.util.Collections.emptyMap();
    }

    private boolean matchesProfile() { return model == VehicleProfile.model() && route == VehicleProfile.route(); }

    private void poll() {
        long afterTs;
        synchronized (this) {
            if (closed || active != this || !matchesProfile()) return;
            afterTs = lastSnapshotTs;
        }
        CanSpiDecoder.Snapshot snapshot;
        try { snapshot = fetch.apply(afterTs); }
        catch (RuntimeException e) { snapshot = null; }
        synchronized (this) {
            if (closed || active != this || !matchesProfile()) return; // A retired session cannot publish late data.
            long now = System.currentTimeMillis();
            boolean valid = cache.accept(snapshot, now);
            if (valid && snapshot != null && snapshot.timestampMs > lastSnapshotTs) lastSnapshotTs = snapshot.timestampMs;
            receivedAt = valid ? Math.min(now, snapshot.timestampMs) : 0;
            reason = valid ? "CAN receiving" : "CAN no fresh data";
            PackEnergy.acceptNative(valid ? snapshot : null, now);
            long delay = BackgroundMonitor.nativeCanDelayMs(BackgroundMonitor.isUiVisible(), evccCoversNativeCan(now));
            scheduleNextLocked(delay);
        }
    }

    static NativeCanSignals.Reading reading(int key, double low, double high) {
        NativeCanFallback owner = active;
        if (owner == null || !owner.matchesProfile()) return null;
        NativeCanSignals.Reading r = owner.cache.reading(key, low, high, System.currentTimeMillis());
        if (r == null && key == EvccApiChannel.CAN_ODOMETER_HIRES && VehicleProfile.usesE245CanLayout())
            r = owner.cache.reading(E245CanSignals.ODOMETER_BACKUP, low, high, System.currentTimeMillis());
        return r;
    }

    static Double scalar(int key, double low, double high) {
        NativeCanSignals.Reading r = reading(key, low, high);
        return r == null ? null : r.value;
    }

    static PackEnergy.Reading energy(long now) {
        NativeCanFallback owner = active;
        if (owner == null || !owner.matchesProfile()) return null;
        synchronized (owner.cache) {
            NativeCanSignals.Reading left = owner.cache.reading(EvccApiChannel.CAN_ENERGY_LEFT, 0, 163800, now);
            NativeCanSignals.Reading room = owner.cache.reading(EvccApiChannel.CAN_ROOM_WH, 0, 163800, now);
            NativeCanSignals.Reading soh = owner.cache.reading(EvccApiChannel.CAN_SOH_PCT, .1, 100, now);
            NativeCanSignals.Reading sohPwr = owner.cache.reading(EvccApiChannel.CAN_SOH_POWER_PCT, .1, 100, now);
            if (left == null || room == null || left.atMs != room.atMs || left.value + room.value < 1000) return null;
            return new PackEnergy.Reading(left.value, room.value, soh == null ? Double.NaN : soh.value,
                    sohPwr == null ? Double.NaN : sohPwr.value, left.atMs);
        }
    }

    static String reason() {
        NativeCanFallback owner = active;
        if (owner == null || !owner.matchesProfile()) return "CAN awaiting data";
        return owner.receivedAt > 0 && lastUpdatedMs() == 0 ? "CAN no fresh data" : owner.reason;
    }
    static long lastUpdatedMs() {
        NativeCanFallback owner = active;
        if (owner == null || !owner.matchesProfile()) return 0;
        long at = owner.receivedAt, age = System.currentTimeMillis() - at;
        return at > 0 && age >= 0 && age <= NativeCanSignals.FRESH_MS ? at : 0;
    }

    @Override public synchronized void close() {
        closed = true;
        if (nextPoll != null) { nextPoll.cancel(false); nextPoll = null; }
        if (worker != null) worker.shutdownNow();
        cache.clear();
        receivedAt = 0;
        if (active == this) { active = null; PackEnergy.clearNative(); }
    }

    // Pure-cache integration tests do not create a socket or a worker.
    private NativeCanFallback() { fetch = null; cache = new NativeCanSignals.Cache(entries()); active = this; }
    static void sampleForTest(CanSpiDecoder.Snapshot snapshot, long now) {
        NativeCanFallback owner = active;
        if (owner == null || !owner.matchesProfile()) {
            if (owner != null) owner.close();
            owner = new NativeCanFallback();
        }
        boolean valid = owner.cache.accept(snapshot, now);
        owner.receivedAt = valid ? Math.min(now, snapshot.timestampMs) : 0;
        PackEnergy.acceptNative(valid ? snapshot : null, now);
    }
    static void resetForTest() { NativeCanFallback owner = active; if (owner != null) owner.close(); }
}
