package com.catfish.battery;

import org.junit.Test;
import static org.junit.Assert.*;

public class PortraitSchematicLayoutTest {
    @Test public void enlargedPackKeepsOriginalAnchorsAndReversibleTouches() {
        var camera = PortraitSchematicLayout.PACK;
        // The unchanged tray spans x ~150..780. It now occupies most of the portrait width.
        assertTrue((camera.x(780) - camera.x(150)) / PortraitSchematicLayout.WIDTH > .85);
        for (float x : new float[]{150,430,764}) assertEquals(x,camera.sourceX(camera.x(x)),.001);
        for (float y : new float[]{60,192,392}) assertEquals(y,camera.sourceY(camera.y(y)),.001);
        assertEquals(camera.x(764),PortraitSchematicLayout.route(FlowGeometry.HV)[0],0);
        assertEquals(camera.y(192),PortraitSchematicLayout.route(FlowGeometry.HV)[1],0);
        assertEquals(camera.x(430),PortraitSchematicLayout.route(FlowGeometry.DC)[0],0);
        assertEquals(camera.y(392),PortraitSchematicLayout.route(FlowGeometry.DC)[1],0);
    }

    @Test public void rangeSwipeCoordinatesRemainIndependentOfPackCamera() {
        var range=PortraitSchematicLayout.RANGE;
        assertEquals(18,range.x(884),.001);
        assertEquals(646,range.y(8),.001);
        assertEquals(1278,range.sourceX(range.x(1278)),.001);
        assertEquals(136,range.sourceY(range.y(136)),.001);
        assertNotEquals(PortraitSchematicLayout.PACK.x(884),range.x(884),.1);
    }

    @Test public void everyPeripheralAndSensorFitsItsScrollableViewport() {
        for(int width:new int[]{400,900,1320,1440}) {
            float scale=PortraitSchematicLayout.scale(width);
            int height=PortraitSchematicLayout.height(width,true,12,0);
            assertTrue((PortraitSchematicLayout.SENSOR_TOP+34+3*62)*scale < height);
            for(int route=0;route<4;route++) {
                float[] xy=PortraitSchematicLayout.route(route);
                for(int i=0;i<xy.length;i+=2) {
                    assertTrue(xy[i]>=0 && xy[i]*scale<=width);
                    assertTrue(xy[i+1]>=0 && xy[i+1]*scale<=height);
                }
            }
            assertTrue((646+3*92+78)*scale < PortraitSchematicLayout.height(width,false,0,8));
        }
    }

    @Test public void converterWireAndGlowAvoidPackCaption() {
        float[] route=PortraitSchematicLayout.route(FlowGeometry.DC);
        // Label is centered at (380,603). Include the flow halo around its glyph bounds.
        for(int i=2;i<route.length;i+=2) {
            for(int step=0;step<=100;step++) {
                float f=step/100f, x=route[i-2]+(route[i]-route[i-2])*f, y=route[i-1]+(route[i+1]-route[i-1])*f;
                assertFalse("DC wire crosses caption or its halo", x>=298 && x<=462 && y>=572 && y<=617);
            }
        }
    }

    @Test public void moduleColumnsKeepReadableTilesAtCarAndPhoneWidths() {
        assertEquals(2,WindowLayoutProfile.columns(1320,620,18,2));
        assertEquals(1,WindowLayoutProfile.columns(900,620,18,2));
        int moduleWidth=(1320-18)/2;
        assertEquals(5,WindowLayoutProfile.columns(moduleWidth-36,104,8,10));
        assertEquals(6,WindowLayoutProfile.rows(30,5));
    }
}
