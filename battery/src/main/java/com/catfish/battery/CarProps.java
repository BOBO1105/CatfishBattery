package com.catfish.battery;

import android.annotation.SuppressLint;
import android.content.Context;

/**
 * One android.car CarPropertyManager per process, read only, through reflection (android.car is the head unit's
 * system library). Built once and kept, never rebuilt per failed read (that leaked a Car connection each time):
 * runtime grants such as CAR_ENERGY apply to the same manager. Null while the car service is unavailable.
 * shortcut: if the car service restarts, reads fail (unavailable, fail closed) until the app restarts; add a
 * CarServiceLifecycleListener if that is ever seen on the car.
 */
@SuppressLint("PrivateApi")
final class CarProps {
    static final int INFO_MODEL = 0x11100102;
    private static Object manager;

    private CarProps() { }

    static synchronized Object manager(Context context) {
        if (manager != null) return manager;
        try {
            Class<?> carClass = Class.forName("android.car.Car");
            Object car = carClass.getMethod("createCar", Context.class).invoke(null, context.getApplicationContext());
            if (car != null) manager = carClass.getMethod("getCarManager", String.class).invoke(car, "property");
        } catch (ReflectiveOperationException | RuntimeException e) {
            manager = null; // no car service yet: the next caller tries again
        }
        return manager;
    }

    /** Static Android Automotive model identifier. A missing value leaves build-based detection available. */
    static String infoModel(Context context) {
        String model = readGlobal(manager(context), INFO_MODEL, String.class);
        if (model == null) return null;
        model = model.trim();
        return model.isEmpty() ? null : model;
    }

    /** AVAILABLE, area zero and exact property/type. Static information can have timestamp zero. */
    static <T> T readGlobal(Object manager, int id, Class<? extends T> type) {
        return readArea(manager, id, 0, type);
    }

    /** AVAILABLE, matching areaId and exact property/type. Static information can have timestamp zero. */
    static <T> T readArea(Object manager, int id, int areaId, Class<? extends T> type) {
        if (manager == null) return null;
        try {
            Object value = manager.getClass().getMethod("getProperty", Class.class, int.class, int.class)
                    .invoke(manager, type, id, areaId);
            if (value == null) return null;
            Class<?> cls = value.getClass();
            if (!Integer.valueOf(0).equals(cls.getMethod("getStatus").invoke(value))
                    || !Integer.valueOf(areaId).equals(cls.getMethod("getAreaId").invoke(value))
                    || !Integer.valueOf(id).equals(cls.getMethod("getPropertyId").invoke(value))) return null;
            long timestamp = (Long) cls.getMethod("getTimestamp").invoke(value);
            if (timestamp < 0 || (timestamp == 0 && id != INFO_MODEL && id != Lynk08Vhal.CAPACITY_WH)) return null;
            Object raw = cls.getMethod("getValue").invoke(value);
            return type.isInstance(raw) ? type.cast(raw) : null;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }
}
