package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

/** The drawing and the Cells view follow whatever pack the BMS reports, not only the known 112-134 cell packs. */
public class PackAdaptsTest {
    @After public void clean() { I18n.setZh(false); }

    @Test public void everyCellCountUpToTheCapGetsATileOfItsOwn() {
        for (int cells = 8; cells <= VehicleProfile.MAX_CELLS; cells++) {
            float[][] tiles = SchematicGeometry.tiles(cells);
            assertEquals(cells, tiles.length);
            int[][] ranges = CellsModel.moduleRanges(cells);
            int covered = 0;
            for (int[] r : ranges) covered += r[1];
            assertEquals("Cells view covers " + cells, cells, covered);
            for (int i = 0; i < cells; i++) {
                float[] a = tiles[i];
                assertEquals(i + 1, (int) a[0]);
                float[] at = SchematicGeometry.MODULE_AT[(int) a[1]];
                assertTrue(a[2] >= at[0] - .01f && a[2] + a[4] <= at[0] + SchematicGeometry.MODULE_W + .01f);
                assertTrue(a[3] >= at[1] - .01f && a[3] + a[5] <= at[1] + SchematicGeometry.MODULE_H + .01f);
                assertTrue(cells + " cells: tile " + (i + 1) + " too small", a[4] >= 8 && a[5] >= 8);
                for (int j = i + 1; j < cells; j++) { // no two tiles overlap
                    float[] b = tiles[j];
                    boolean apart = a[2] + a[4] <= b[2] + .01f || b[2] + b[4] <= a[2] + .01f
                            || a[3] + a[5] <= b[3] + .01f || b[3] + b[5] <= a[3] + .01f;
                    assertTrue(cells + " cells: tiles " + (i + 1) + " and " + (j + 1) + " overlap", apart);
                }
            }
        }
    }

    @Test public void theCellsViewShowsAsManySensorsAsThePackHas() throws Exception {
        for (int n : new int[] {8, 12, 16, 33}) {
            JSONObject data = new JSONObject("{\"streamConnected\":true,\"expectedCellCount\":116,\"expectedCellTempCount\":" + n
                    + ",\"cellTemps\":[{\"sensor\":" + n + ",\"tempC\":20}],\"cells\":[]}");
            CellsModel m = CellsModel.from(data);
            assertEquals(n, m.sensors.size());
            assertEquals("20 °C", m.sensors.get(n - 1).text);
            assertEquals(n == 12, m.sensors.get(0).label.contains("P1"));
        }
        assertTrue(new SchematicData(new JSONObject("{\"streamConnected\":true,\"expectedCellTempCount\":12}")).namedSensors);
        assertFalse(new SchematicData(new JSONObject("{\"streamConnected\":true,\"expectedCellTempCount\":8}")).namedSensors);
        assertFalse(new SchematicData(new JSONObject("{\"streamConnected\":true,\"expectedCellTempCount\":33}")).namedSensors);
    }
}
