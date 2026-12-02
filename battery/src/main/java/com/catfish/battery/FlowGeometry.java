package com.catfish.battery;

/** Pack-local positions, including the original margins for the external nodes. */
final class FlowGeometry {
    static final int LEFT = -100, WIDTH = 1390, HEIGHT = 470;
    static final int HV = 0, DC = 1, LV = 2, CHARGER = 3;
    private static final float[][] ROUTES = {
            SchematicGeometry.flowPath("hv"), SchematicGeometry.flowPath("dc"), SchematicGeometry.flowPath("lv"),
            SchematicGeometry.flowPath("chg")
    };
    private static final String[] KEYS = {"hv", "dc", "lv", "chg"};
    private static final float[][] LENGTHS = new float[ROUTES.length][];

    static {
        for (int route = 0; route < ROUTES.length; route++) {
            float[] points = ROUTES[route];
            float[] lengths = new float[points.length / 2];
            for (int i = 1; i < lengths.length; i++) {
                int p = 2 * i;
                lengths[i] = lengths[i - 1] + (float) Math.hypot(
                        points[p] - points[p - 2], points[p + 1] - points[p - 1]);
            }
            LENGTHS[route] = lengths;
        }
    }

    static float scale(int width, int height) {
        return Math.min(width / (float) WIDTH, height / (float) HEIGHT);
    }

    static float originX(int width, float scale) {
        return (width - WIDTH * scale) / 2 - LEFT * scale;
    }

    static float originY(int height, float scale) {
        return (height - HEIGHT * scale) / 2;
    }

    static boolean plugged(double acHandle, double dcHandle) {
        return (acHandle >= 1 && acHandle <= 3) || (dcHandle >= 1 && dcHandle <= 3);
    }

    static int activeRoutes(double amps, boolean plugged, boolean converterOn) {
        int routes = converterOn ? (1 << DC) | (1 << LV) : 0;
        if (amps > 0.5 && amps <= 1000) routes |= 1 << HV;
        if (amps < -0.5 && amps >= -1000) routes |= 1 << (plugged ? CHARGER : HV);
        return routes;
    }

    /**
     * Routes that show moving dots: while charging the pack wire runs too (the overlay reverses it, towards the pack).
     */
    static int drawn(int active) {
        int routes = active;
        if ((active & (1 << CHARGER)) != 0) routes |= 1 << HV;
        return routes;
    }

    /** Length of a route in design units. */
    static float length(int route) {
        float[] lengths = LENGTHS[route];
        return lengths[lengths.length - 1];
    }

    /** The points of a route (x, y interleaved), for drawing it. */
    static float[] points(int route) { return ROUTES[route].clone(); }

    static float[] points(int route, SchematicGeometry.Fit fit) {
        return SchematicGeometry.flowPath(KEYS[route], fit.sideOutset(), fit.verticalOutset());
    }

    static float length(float[] points) {
        float length = 0;
        for (int i = 2; i < points.length; i += 2)
            length += (float) Math.hypot(points[i] - points[i - 2], points[i + 1] - points[i - 1]);
        return length;
    }

    static void position(float[] points, float fraction, float[] xy) {
        float distance = Math.max(0, Math.min(1, fraction)) * length(points);
        for (int i = 2; i < points.length; i += 2) {
            float segment = (float) Math.hypot(points[i] - points[i - 2], points[i + 1] - points[i - 1]);
            if (distance <= segment || i == points.length - 2) {
                float blend = segment == 0 ? 0 : distance / segment;
                xy[0] = points[i - 2] + blend * (points[i] - points[i - 2]);
                xy[1] = points[i - 1] + blend * (points[i + 1] - points[i - 1]);
                return;
            }
            distance -= segment;
        }
    }

    static void position(int route, float fraction, float[] xy) {
        float[] points = ROUTES[route];
        float[] lengths = LENGTHS[route];
        float distance = fraction * lengths[lengths.length - 1];
        int segment = 1;
        while (segment < lengths.length - 1 && distance > lengths[segment]) segment++;
        float blend = (distance - lengths[segment - 1]) / (lengths[segment] - lengths[segment - 1]);
        int index = segment * 2;
        xy[0] = points[index - 2] + blend * (points[index] - points[index - 2]);
        xy[1] = points[index - 1] + blend * (points[index + 1] - points[index - 1]);
    }

    private FlowGeometry() { }
}
