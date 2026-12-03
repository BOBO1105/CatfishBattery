package com.catfish.battery;

/** Portrait camera and peripheral slots. Original pack points/geometry remain unchanged. */
final class PortraitSchematicLayout {
    static final float WIDTH = 760;
    static final Transform PACK = new Transform(1.1f, -130, 90);
    static final Transform RANGE = slot(884, 8, 394, 18, 646, 350);
    static final Transform LOADS = slot(884, 148, 394, 392, 646, 350);
    static final Transform CONVERTER = slot(574, 352, 282, 18, 842, 350);
    static final Transform LOW_VOLTAGE = slot(884, 352, 394, 392, 842, 350);
    static final float SENSOR_TOP = 998;
    static final int SENSOR_COLUMNS = 4;

    static final class Transform {
        final float scale, x, y;
        Transform(float scale, float x, float y) { this.scale = scale; this.x = x; this.y = y; }
        float x(float source) { return x + source * scale; }
        float y(float source) { return y + source * scale; }
        float sourceX(float output) { return (output - x) / scale; }
        float sourceY(float output) { return (output - y) / scale; }
    }

    private static Transform slot(float left, float top, float width, float x, float y, float targetWidth) {
        float scale = targetWidth / width;
        return new Transform(scale, x - left * scale, y - top * scale);
    }

    static float scale(int pixels) { return Math.max(0, pixels) / WIDTH; }
    static int height(int width, boolean verified, int sensors, int metrics) {
        float bottom = verified ? (sensors > 0 ? SENSOR_TOP + 34 + WindowLayoutProfile.rows(sensors, SENSOR_COLUMNS) * 62 : 980)
                : 636 + Math.max(1, WindowLayoutProfile.rows(metrics, 2)) * 92;
        return Math.round((bottom + 18) * scale(width));
    }

    /** Original pack ports mapped by the same camera used to draw the pack and hit-test it. */
    static float[] route(int route) {
        return switch (route) {
            case FlowGeometry.HV -> new float[]{PACK.x(764),PACK.y(192),750,PACK.y(192),750,682,742,682};
            case FlowGeometry.DC -> new float[]{PACK.x(430),PACK.y(392),PACK.x(430),540,280,580,280,616,6,616,6,880,18,880};
            case FlowGeometry.LV -> new float[]{368,886,392,886};
            case FlowGeometry.CHARGER -> new float[]{368,804,380,804,380,736,392,736};
            default -> throw new IllegalArgumentException("Unknown route " + route);
        };
    }

    private PortraitSchematicLayout() { }
}
