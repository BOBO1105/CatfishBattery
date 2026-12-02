package com.catfish.battery;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Shared freshness/validity mechanics; each audited vehicle supplies its own decoder table. */
final class NativeCanSignals {
    static final long FRESH_MS = 3500;
    static final class Entry {
        final int key;
        final CanSpiDecoder.Signal signal;
        final double low, high;
        Entry(int key, int bus, int frame, String name, int start, int length, boolean signed,
              double scale, double offset, String unit, double low, double high) {
            this(key, new CanSpiDecoder.Signal(name, bus, frame, start, length, signed, scale, offset, unit), low, high);
        }
        Entry(int key, CanSpiDecoder.Signal signal, double low, double high) {
            this.key = key; this.signal = signal;
            this.low = low; this.high = high;
        }
        double value(CanSpiDecoder.Snapshot snapshot) {
            double v = signal.value(snapshot);
            if (!Double.isFinite(v) || v < low || v > high || !CapiHybridSignals.valid(key, v)) return Double.NaN;
            if (key == CarSignals.CURRENT_GEAR) return new int[]{4, 2, 1, 8, 8}[(int) v];
            return v;
        }
        String source() { return "CAN bus" + signal.bus + " 0x" + Integer.toHexString(signal.frameId) + " " + signal.name; }
    }
    static final class Reading {
        final double value;
        final long atMs;
        final String source;
        Reading(double value, long atMs, String source) { this.value = value; this.atMs = atMs; this.source = source; }
    }
    /** Replace the entire snapshot: absent/invalid fields must never retain a previous good value. */
    static final class Cache {
        private Map<Integer, Reading> values = Collections.emptyMap();
        private long lastTimestamp;
        private final Map<Integer, Entry> entries;
        Cache(Map<Integer, Entry> entries) { this.entries = entries; }
        synchronized boolean accept(CanSpiDecoder.Snapshot snapshot, long now) {
            if (snapshot == null || snapshot.timestampMs <= lastTimestamp || snapshot.timestampMs <= 0
                    || snapshot.timestampMs > now + 1000 || now - snapshot.timestampMs > FRESH_MS) { clear(); return false; }
            lastTimestamp = snapshot.timestampMs;
            Map<Integer, Reading> next = new LinkedHashMap<>();
            for (Entry e : entries.values()) {
                double v = e.value(snapshot);
                if (Double.isFinite(v)) next.put(e.key, new Reading(v, Math.min(now, snapshot.timestampMs), e.source()));
            }
            values = next;
            return !next.isEmpty();
        }
        synchronized Reading reading(int key, double low, double high, long now) {
            Reading r = values.get(key);
            return r != null && now >= r.atMs && now - r.atMs <= FRESH_MS && r.value >= low && r.value <= high ? r : null;
        }
        synchronized void clear() { values = Collections.emptyMap(); }
    }
    private NativeCanSignals() { }
}
