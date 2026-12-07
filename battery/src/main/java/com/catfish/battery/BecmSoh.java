package com.catfish.battery;

import android.content.Context;

import dalvik.system.PathClassLoader;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Guarded read-only UDS/DoIP (0x22 only) reader through the OEM VehicleDiagIF middleware.
 * Only in Park: gear events from CarPropertyManager void the read the moment either gear leaves Park or turns unknown,
 * every single request passes UdsPolicy.require(ecu, request) right before sendUdsPayload, and releaseDiagWay() always
 * runs in finally.
 */
final class BecmSoh {
    static final int GEAR_SELECTION = 0x11400400, CURRENT_GEAR = 0x11400401, PARK = 4;
    private static final int MODE = 5;
    private static final char TESTER = 0x0E80;
    private static final char BECM = UdsPolicy.BECM;
    private static final byte[] REQUEST = UdsPolicy.BECM_SOH;
    private static final long READ_BUDGET_S = 18;
    private static final long SINGLE_ITEM_TIMEOUT_MS = 1200;
    private static final String[] SDK_APK_CANDIDATES = {
            "/system/app/geely_dxapp/geely_dxapp.apk",
            "/system/app/Dxapp/Dxapp.apk"
    };

    private BecmSoh() { }

    /** Percent from a positive 62 49 6D reply (4 data bytes, big endian, 0.01 % per bit); NaN otherwise. */
    static double decode(byte[] reply) {
        if (reply == null || reply.length != 7 || (reply[0] & 0xFF) != 0x62 || reply[1] != 0x49 || reply[2] != 0x6D)
            return Double.NaN;
        long raw = 0;
        for (int i = 3; i < 7; i++) raw = (raw << 8) | (reply[i] & 0xFF);
        double pct = raw / 100.0;
        return pct > 0 && pct <= 100 ? pct : Double.NaN;
    }

    static boolean sameDay(long aMs, long bMs, ZoneId zone) {
        return Instant.ofEpochMilli(aMs).atZone(zone).toLocalDate().equals(Instant.ofEpochMilli(bMs).atZone(zone).toLocalDate());
    }

    /** Resolve the installed OEM diagnostic APK path (supports both China Galaxy E5 geely_dxapp and export Dxapp). */
    static String resolveSdkApk(Context context) {
        if (context != null) {
            for (String pkg : new String[] { "com.geely.dxapp", "com.geely.diagclient" }) {
                try {
                    android.content.pm.ApplicationInfo info = context.getPackageManager().getApplicationInfo(pkg, 0);
                    if (info != null && info.sourceDir != null && new File(info.sourceDir).isFile()) return info.sourceDir;
                } catch (Exception ignored) { }
            }
        }
        for (String path : SDK_APK_CANDIDATES) {
            if (new File(path).isFile()) return path;
        }
        return SDK_APK_CANDIDATES[1];
    }

    static String librarySearchPath(String apkPath) {
        File parent = new File(apkPath).getParentFile();
        String extracted = parent == null ? "" : new File(parent, "lib/arm64").getPath() + ":";
        return extracted + apkPath + "!/lib/arm64-v8a:/vendor/lib64:/system/lib64";
    }

    /**
     * Park from gear events, the way the car reports them: both GEAR_SELECTION and CURRENT_GEAR must be Park.
     * Any step out of Park, an unknown value or an error event bumps the generation, so a token taken in Park stays
     * void even if the car comes back to Park. Every token also expires with the read's deadline.
     */
    static final class ParkGuard implements AutoCloseable {
        private final LongSupplier clock;
        private final long deadline;
        private Integer selection, current;
        private boolean seenSelection, seenCurrent, parked;
        private int generation;
        Runnable closer = () -> { };

        ParkGuard(LongSupplier clock, long budgetNs) {
            this.clock = clock;
            this.deadline = clock.getAsLong() + budgetNs;
        }

        synchronized void onGear(int property, Integer value) {
            if (property == GEAR_SELECTION) { selection = value; seenSelection = true; }
            else if (property == CURRENT_GEAR) { current = value; seenCurrent = true; }
            else return;
            boolean now = selection != null && selection == PARK && current != null && current == PARK;
            if (parked && !now) generation++;
            parked = now;
            notifyAll();
        }

        /** A one-off read for a gear that has had no event yet; it never overrides an event. */
        synchronized void seed(int property, Integer value) {
            if ((property == GEAR_SELECTION && !seenSelection) || (property == CURRENT_GEAR && !seenCurrent)) onGear(property, value);
        }

        synchronized int awaitPark(long timeoutMs) throws IOException, InterruptedException {
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (!parked) {
                long left = end - System.nanoTime();
                if (left <= 0) throw new IOException("Park not confirmed: " + describe());
                wait(Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
            }
            return generation;
        }

        synchronized void check(int token) throws IOException {
            if (!parked || generation != token) throw new IOException("Left Park or gear unknown: " + describe());
            if (clock.getAsLong() > deadline) throw new IOException("BECM read took too long");
        }

        private String describe() { return "selection=" + selection + " current=" + current; }

        @Override public void close() { closer.run(); }
    }

    /** One guarded DID 496D read; throws with the reason when anything is off. */
    static double read(Context context) throws Exception {
        DoipSnapshot snap = readDiagnostics(context);
        if (snap == null || !Double.isFinite(snap.sohPct)) throw new IOException("No valid BECM SOH response");
        return snap.sohPct;
    }

    /** One guarded read-only 0x22 diagnostic batch across all whitelisted ECUs/DIDs in Park. */
    static DoipSnapshot readDiagnostics(Context context) throws Exception {
        UdsPolicy.require(BECM, REQUEST); // sanity check before opening anything
        try (ParkGuard park = watchGear(context)) {
            int token = park.awaitPark(2000);
            return readBatchInPark(context, park, token);
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        }
    }

    /** Gear events from the shared CarPropertyManager (read only); fails closed when they cannot be registered. */
    @android.annotation.SuppressLint("PrivateApi")
    private static ParkGuard watchGear(Context context) throws Exception {
        Object manager = CarProps.manager(context);
        if (manager == null) throw new IOException("Car service unavailable");
        ParkGuard guard = new ParkGuard(System::nanoTime, TimeUnit.SECONDS.toNanos(READ_BUDGET_S));
        Class<?> type = Class.forName("android.car.hardware.property.CarPropertyManager$CarPropertyEventCallback");
        Object callback = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, values) -> {
            switch (method.getName()) {
                case "onChangeEvent": {
                    Object v = values[0];
                    int id = (Integer) v.getClass().getMethod("getPropertyId").invoke(v);
                    int status = (Integer) v.getClass().getMethod("getStatus").invoke(v);
                    Object gear = v.getClass().getMethod("getValue").invoke(v);
                    guard.onGear(id, status == 0 && gear instanceof Integer ? (Integer) gear : null);
                    return null;
                }
                case "onErrorEvent": guard.onGear((Integer) values[0], null); return null;
                case "equals": return proxy == values[0]; // the manager keys its listeners by callback
                case "hashCode": return System.identityHashCode(proxy);
                case "toString": return "CFBecmParkGuard";
                default: return null;
            }
        });
        Method unregister = manager.getClass().getMethod("unregisterCallback", type);
        guard.closer = () -> {
            try { unregister.invoke(manager, callback); } catch (ReflectiveOperationException | RuntimeException ignored) { }
        };
        Method register = manager.getClass().getMethod("registerCallback", type, int.class, float.class);
        Method getInt = manager.getClass().getMethod("getIntProperty", int.class, int.class);
        for (int id : new int[]{GEAR_SELECTION, CURRENT_GEAR}) {
            if (!(Boolean) register.invoke(manager, callback, id, 0f)) {
                guard.close();
                throw new IOException("Gear events unavailable");
            }
            try { guard.seed(id, (Integer) getInt.invoke(manager, id, 0)); } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }
        return guard;
    }

    private static DoipSnapshot readBatchInPark(Context context, ParkGuard park, int token) throws Exception {
        park.check(token);
        String sdkApk = resolveSdkApk(context);
        if (!new File(sdkApk).isFile()) throw new IOException("OEM DoIP diagnostic APK not present on this vehicle");
        PathClassLoader sdk = new PathClassLoader(sdkApk, librarySearchPath(sdkApk), BecmSoh.class.getClassLoader());
        Class<?> api = sdk.loadClass("com.geely.udsmiddleware.VehicleDiagIF");
        Class<?> listener = sdk.loadClass("com.geely.udsmiddleware.IVehicleDiagListener");
        Object client = api.getConstructor().newInstance();
        LinkedBlockingQueue<Object> responses = new LinkedBlockingQueue<>();
        AtomicBoolean awaiting = new AtomicBoolean();
        AtomicInteger expectedSource = new AtomicInteger();
        Object callback = Proxy.newProxyInstance(sdk, new Class<?>[]{listener}, (proxy, method, values) -> {
            if (!awaiting.get()) return null;
            if (method.getName().equals("onUdsResponse") && (Integer) values[0] == MODE
                    && ((Character) values[1]).charValue() == expectedSource.get() && (Character) values[2] == TESTER) {
                byte[] data = (byte[]) values[4];
                int length = (Integer) values[3];
                if (data != null && length > 0 && length <= data.length) responses.offer(Arrays.copyOf(data, length));
            } else if (method.getName().equals("onDoIPMessageSendNackNotification")) {
                responses.offer("DoIP NACK " + values[0]);
            }
            return null;
        });
        api.getMethod("registeListener", listener).invoke(client, callback);
        // China Galaxy E5 geely_dxapp.apk calls context.getFilesDir() inside init(Context); pass application context when available.
        Context initCtx = context != null && context.getApplicationContext() != null ? context.getApplicationContext() : context;
        api.getMethod("init", Context.class).invoke(client, initCtx);
        Method status = api.getMethod("getStatusWithMiddleware");
        long readyBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!(Boolean) status.invoke(client)) {
            park.check(token);
            if (System.nanoTime() >= readyBy) throw new IOException("Middleware did not become ready");
            Thread.sleep(100);
        }
        Method getMode = api.getMethod("getCurDiagType");
        int currentMode = (Integer) getMode.invoke(client);
        if (currentMode != 0) throw new IOException("Diagnostic channel busy, mode " + currentMode);
        park.check(token);
        int result = (Integer) api.getMethod("takeDiagWay", int.class, char.class, int.class).invoke(client, MODE, TESTER, 1);
        if (result != 0) throw new IOException("Middleware declined the diagnostic channel: " + result);
        Method sendPayload = api.getMethod("sendUdsPayload", int.class, char.class, char.class, int.class, byte[].class);
        DoipSnapshot.Builder builder = new DoipSnapshot.Builder(System.currentTimeMillis());
        java.util.Map<Character, Integer> ecuMisses = new java.util.HashMap<>();
        java.util.Map<Character, Integer> ecuHits = new java.util.HashMap<>();
        try {
            park.check(token);
            if ((Integer) getMode.invoke(client) != MODE) throw new IOException("Requested diagnostic mode did not become active");
            for (UdsPolicy.ReadItem item : UdsPolicy.DIAGNOSTIC_ITEMS) {
                int misses = ecuMisses.getOrDefault(item.ecu, 0);
                int hits = ecuHits.getOrDefault(item.ecu, 0);
                if (hits == 0 && misses >= 3) continue; // ECU unreachable or unsupported on this model; auto-skip
                park.check(token);
                responses.clear();
                expectedSource.set(item.ecu);
                awaiting.set(true);
                UdsPolicy.require(item.ecu, item.request);
                boolean accepted = (Boolean) sendPayload.invoke(client, MODE, TESTER, item.ecu, item.request.length, item.request);
                boolean matched = false;
                if (accepted) {
                    byte[] reply = awaitSingleResponse(responses, item.did, park, token);
                    if (reply != null) matched = builder.acceptReply(item.ecu, item.did, reply);
                }
                awaiting.set(false);
                if (matched) {
                    ecuHits.put(item.ecu, hits + 1);
                    ecuMisses.put(item.ecu, 0);
                } else {
                    int nextMisses = misses + 1;
                    ecuMisses.put(item.ecu, nextMisses);
                    // If the core BECM itself does not speak our first 3 core DIDs, bail out early for unsupported models
                    if (item.ecu == UdsPolicy.BECM && hits == 0 && nextMisses >= 3) break;
                }
            }
            DoipSnapshot snap = builder.build();
            if (!snap.hasAny()) throw new IOException("No positive DoIP responses");
            return snap;
        } finally {
            awaiting.set(false);
            try {
                if ((Integer) getMode.invoke(client) == MODE) api.getMethod("releaseDiagWay").invoke(client);
            } catch (Exception ignored) { }
        }
    }

    private static byte[] awaitSingleResponse(LinkedBlockingQueue<Object> responses, int did, ParkGuard park, int token) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SINGLE_ITEM_TIMEOUT_MS);
        int hi = (did >> 8) & 0xFF, lo = did & 0xFF;
        while (System.nanoTime() < deadline) {
            park.check(token);
            Object item = responses.poll(80, TimeUnit.MILLISECONDS);
            if (item == null) continue;
            if (item instanceof String) return null; // NACK for this ECU/DID; skip gracefully
            if (!(item instanceof byte[])) continue;
            byte[] reply = (byte[]) item;
            if (reply.length == 3 && (reply[0] & 0xFF) == 0x7F && reply[1] == 0x22) {
                if (reply[2] == 0x78) {
                    deadline = Math.max(deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500));
                    continue; // response pending
                }
                return null; // negative response for this DID; skip gracefully
            }
            if (reply.length >= 4 && (reply[0] & 0xFF) == 0x62 && (reply[1] & 0xFF) == hi && (reply[2] & 0xFF) == lo) {
                return reply;
            }
        }
        return null;
    }
}
