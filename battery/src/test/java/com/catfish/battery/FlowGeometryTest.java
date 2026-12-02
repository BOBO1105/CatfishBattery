package com.catfish.battery;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class FlowGeometryTest {
    @Test public void responsiveRoutesJoinThePackToTheMovedCards() {
        for (var fit : new SchematicGeometry.Fit[]{SchematicGeometry.fit(1840, 556), SchematicGeometry.fit(2440, 950)}) {
            for (int route = 0; route < 4; route++) {
                float[] p = FlowGeometry.points(route, fit), xy = new float[2];
                String key = new String[]{"hv", "dc", "lv", "chg"}[route];
                assertArrayEquals(SchematicGeometry.flowPath(key, fit.sideOutset(), fit.verticalOutset()), p, 0);
                FlowGeometry.position(p, 0, xy);
                assertArrayEquals(new float[]{p[0], p[1]}, xy, .001f);
                FlowGeometry.position(p, 1, xy);
                assertArrayEquals(new float[]{p[2], p[3]}, xy, .001f);
                FlowGeometry.position(p, .5f, xy);
                assertArrayEquals(new float[]{(p[0]+p[2])/2, (p[1]+p[3])/2}, xy, .001f);
            }
            float[] dc = FlowGeometry.points(FlowGeometry.DC, fit), lv = FlowGeometry.points(FlowGeometry.LV, fit);
            assertArrayEquals(new float[]{430, 392}, new float[]{dc[0], dc[1]}, 0); // pack anchor stays fixed
            assertEquals(392 + fit.verticalOutset(), dc[3], .001f);
            assertEquals(dc[3], lv[1], .001f);
            assertEquals(lv[1], lv[3], .001f);
        }
    }

    @Test public void mappingFitsBothAxesAndKeepsOuterRoutesVisible() {
        float scale = FlowGeometry.scale(2780, 470);
        assertEquals(1, scale, 0);
        assertEquals(795, FlowGeometry.originX(2780, scale), 0);
        scale = FlowGeometry.scale(1390, 940);
        assertEquals(100, FlowGeometry.originX(1390, scale), 0);
        assertEquals(235, FlowGeometry.originY(940, scale), 0);
    }

    @Test public void dotsTravelAlongTheStaircaseWires() {
        float[] point = new float[2];
        FlowGeometry.position(FlowGeometry.DC, 0.5f, point);
        assertArrayEquals(new float[]{502f, 392}, point, 0);
        FlowGeometry.position(FlowGeometry.HV, 1, point);
        assertArrayEquals(new float[]{884, 192}, point, 0);
    }

    @Test public void chargingAlsoRunsThePackWireTowardsThePack() {
        int drawn = FlowGeometry.drawn(FlowGeometry.activeRoutes(-17.9, true, true));
        assertEquals((1 << FlowGeometry.HV) | (1 << FlowGeometry.DC) | (1 << FlowGeometry.LV)
                | (1 << FlowGeometry.CHARGER), drawn);
        assertEquals(1 << FlowGeometry.HV, FlowGeometry.drawn(FlowGeometry.activeRoutes(5, false, false)));
        assertEquals(0, FlowGeometry.drawn(0));
    }

    @Test public void routingUsesOriginalThresholdsAndPlugHandles() {
        assertEquals(0, FlowGeometry.activeRoutes(0.5, false, false));
        assertEquals(0, FlowGeometry.activeRoutes(-1001, true, false));
        assertEquals(6, FlowGeometry.activeRoutes(Double.NaN, false, true));
        assertEquals(1, FlowGeometry.activeRoutes(-5, FlowGeometry.plugged(4, 0), false));
        assertEquals(8, FlowGeometry.activeRoutes(-5, FlowGeometry.plugged(Double.NaN, 3), false));
        assertEquals(7, FlowGeometry.activeRoutes(5, true, true));
    }
}
