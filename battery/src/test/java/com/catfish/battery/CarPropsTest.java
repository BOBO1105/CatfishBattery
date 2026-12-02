package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class CarPropsTest {
    /** The same public method signatures as the head unit, with no dependency on android.car. */
    public static final class Manager {
        private final Property value;

        Manager(Property value) { this.value = value; }

        public Property getProperty(Class<?> type, int id, int area) {
            assertEquals(String.class, type);
            assertEquals(CarProps.INFO_MODEL, id);
            assertEquals(0, area);
            return value;
        }
    }

    public static final class Property {
        private final int id, area, status;
        private final long timestamp;
        private final Object value;

        Property(int id, int area, int status, long timestamp, Object value) {
            this.id = id; this.area = area; this.status = status; this.timestamp = timestamp; this.value = value;
        }
        public int getPropertyId() { return id; }
        public int getAreaId() { return area; }
        public int getStatus() { return status; }
        public long getTimestamp() { return timestamp; }
        public Object getValue() { return value; }
    }

    private static String read(int id, int area, int status, long timestamp, Object value) {
        return CarProps.readGlobal(new Manager(new Property(id, area, status, timestamp, value)),
                CarProps.INFO_MODEL, String.class);
    }

    @Test public void acceptsAvailableStaticModelWithZeroOrPositiveTimestamp() {
        assertEquals("SiEngine", read(CarProps.INFO_MODEL, 0, 0, 0, "SiEngine"));
        assertEquals("999722", read(CarProps.INFO_MODEL, 0, 0, 20, "999722"));
    }

    @Test public void rejectsUnavailableWrongPropertyAreaTypeAndInvalidTimestamps() {
        assertNull(read(CarProps.INFO_MODEL, 0, 1, 10, "DX11"));
        assertNull(read(CarProps.INFO_MODEL + 1, 0, 0, 10, "DX11"));
        assertNull(read(CarProps.INFO_MODEL, 1, 0, 10, "DX11"));
        assertNull(read(CarProps.INFO_MODEL, 0, 0, 10, 999722));
        assertNull(read(CarProps.INFO_MODEL, 0, 0, -1, "DX11"));
        assertNull(CarProps.readGlobal(null, CarProps.INFO_MODEL, String.class));
    }
}
