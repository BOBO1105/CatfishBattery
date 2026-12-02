package com.catfish.battery;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** A bounded subscribe-only fallback, independent of EVCC availability or authorization.
 * Its decoder is selected by an audited vehicle/firmware capability, never by a missing property alone.
 */
final class NativeCanFallback implements AutoCloseable {
    private static volatile NativeCanFallback active;
    private final L6CanSignals.Cache cache = new L6CanSignals.Cache();
    private final Supplier<CanSpiDecoder.Snapshot> fetch;
    private ScheduledExecutorService worker;
    private boolean closed;
    private volatile String reason = "CAN awaiting data";
    private volatile long receivedAt;

    NativeCanFallback(String product, String buildId, Supplier<CanSpiDecoder.Snapshot> fetch) {
        this.fetch = fetch;
        active = this;
        if (!L6CanSignals.supportsFirmware(product, buildId)) {
            reason = "CAN firmware not verified";
            return;
        }
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "CatfishNativeCAN"); t.setDaemon(true); return t;
        });
        worker.scheduleWithFixedDelay(this::poll, 0, 1, TimeUnit.SECONDS);
    }

    private void poll() {
        CanSpiDecoder.Snapshot snapshot;
        try { snapshot = fetch.get(); }
        catch (RuntimeException e) { snapshot = null; }
        synchronized (this) {
            if (closed) return; // A retired model/session cannot publish a late response.
            long now = System.currentTimeMillis();
            boolean valid = cache.accept(snapshot, now);
            receivedAt = valid ? Math.min(now, snapshot.timestampMs) : 0;
            reason = valid ? "CAN receiving" : "CAN no fresh data";
        }
    }

    static L6CanSignals.Reading reading(int key, double low, double high) {
        NativeCanFallback owner = active;
        return owner == null || !VehicleProfile.usesL6CanLayout() ? null
                : owner.cache.reading(key, low, high, System.currentTimeMillis());
    }

    static Double scalar(int key, double low, double high) {
        L6CanSignals.Reading r = reading(key, low, high);
        return r == null ? null : r.value;
    }

    static PackEnergy.Reading energy(long now) {
        NativeCanFallback owner = active;
        if (owner == null || !VehicleProfile.usesL6CanLayout()) return null;
        synchronized (owner.cache) {
            L6CanSignals.Reading left = owner.cache.reading(EvccApiChannel.CAN_ENERGY_LEFT, 0, 163800, now);
            L6CanSignals.Reading room = owner.cache.reading(EvccApiChannel.CAN_ROOM_WH, 0, 163800, now);
            L6CanSignals.Reading soh = owner.cache.reading(EvccApiChannel.CAN_SOH_PCT, .1, 100, now);
            if (left == null || room == null || left.atMs != room.atMs || left.value + room.value < 1000) return null;
            return new PackEnergy.Reading(left.value, room.value, soh == null ? Double.NaN : soh.value, left.atMs);
        }
    }

    static String reason() {
        NativeCanFallback owner = active;
        if (owner == null) return "CAN awaiting data";
        return owner.receivedAt > 0 && lastUpdatedMs() == 0 ? "CAN no fresh data" : owner.reason;
    }
    static long lastUpdatedMs() {
        NativeCanFallback owner = active;
        if (owner == null || !VehicleProfile.usesL6CanLayout()) return 0;
        long at = owner.receivedAt, age = System.currentTimeMillis() - at;
        return at > 0 && age >= 0 && age <= L6CanSignals.FRESH_MS ? at : 0;
    }

    @Override public synchronized void close() {
        closed = true;
        if (worker != null) worker.shutdownNow();
        cache.clear();
        receivedAt = 0;
        if (active == this) active = null;
    }

    // Pure-cache integration tests do not create a socket or a worker.
    private NativeCanFallback() { fetch = null; active = this; }
    static void sampleForTest(CanSpiDecoder.Snapshot snapshot, long now) {
        NativeCanFallback owner = active;
        if (owner == null) owner = new NativeCanFallback();
        owner.receivedAt = owner.cache.accept(snapshot, now) ? Math.min(now, snapshot.timestampMs) : 0;
    }
    static void resetForTest() { NativeCanFallback owner = active; if (owner != null) owner.close(); }
}
