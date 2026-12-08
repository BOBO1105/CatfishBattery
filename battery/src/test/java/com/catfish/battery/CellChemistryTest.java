package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Mixed-chemistry (AB) battery pack detection, persistence, fault protection, banding, facts,
 * DataSheet transparency, weighted nominal kWh, and logging spread calculations.
 */
public class CellChemistryTest {
    private static final int[] LYNK08_NCM_CELLS = { 1, 28, 29, 56, 57, 84, 85, 112 };
    private static final int[] LYNK08_NCM_MV = { 3923, 3918, 3919, 3918, 3922, 3923, 3921, 3918 };

    @Before @After
    public void reset() {
        VehicleProfile.reset();
        I18n.setZh(false);
    }

    /** Real-car Lynk & Co 08 112-cell AB pack layout: 104 LFP (3275–3278 mV) + 8 NCM (3918–3923 mV). */
    private static int[] lynk08AbVoltages() {
        int[] mv = new int[112];
        Arrays.fill(mv, 3277);
        mv[75 - 1] = 3275;
        mv[87 - 1] = 3275;
        mv[92 - 1] = 3275;
        mv[76 - 1] = 3278;
        mv[7 - 1] = 3276;
        mv[26 - 1] = 3276;
        for (int i = 0; i < LYNK08_NCM_CELLS.length; i++) {
            mv[LYNK08_NCM_CELLS[i] - 1] = LYNK08_NCM_MV[i];
        }
        return mv;
    }

    private static JSONObject cellsJson(int[] mv) throws Exception {
        JSONArray a = new JSONArray();
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int i = 0; i < mv.length; i++) {
            a.put(new JSONObject().put("cell", i + 1).put("millivolts", mv[i]));
            if (mv[i] < min) min = mv[i];
            if (mv[i] > max) max = mv[i];
        }
        return new JSONObject()
                .put("streamConnected", true)
                .put("expectedCellCount", mv.length)
                .put("cellMaxV", max / 1000.0)
                .put("cellMinV", min / 1000.0)
                .put("cells", a)
                .put("vehicle", new JSONObject().put("cells", mv.length).put("seenCells", mv.length).put("ah", 60.3));
    }

    private static boolean isLynk08Nmc(int cell) {
        for (int id : LYNK08_NCM_CELLS) if (id == cell) return true;
        return false;
    }

    private static CellsModel.Tile findCell(CellsModel m, int cell) {
        for (CellsModel.Module mod : m.modules) {
            for (CellsModel.Tile t : mod.tiles) if (t.cell == cell) return t;
        }
        throw new AssertionError("missing cell " + cell);
    }

    private static DataSheet.Row findRow(List<DataSheet.Row> rows, String item) {
        for (DataSheet.Row r : rows) if (item.equals(r.item)) return r;
        return null;
    }

    @Test
    public void detectsLynk08MixedPackAndAvoidsFalseDanger() throws Exception {
        int[] mv = lynk08AbVoltages();
        CellChemistry chem = CellChemistry.analyze(mv, null);
        assertTrue(chem.mixed);
        assertFalse(chem.persisted);
        assertEquals(104, chem.lfp.count);
        assertEquals(8, chem.nmc.count);
        assertEquals(3275, chem.lfp.min);
        assertEquals(3278, chem.lfp.max);
        assertEquals(3277.0, chem.lfp.median, 1e-9);
        assertEquals(3918, chem.nmc.min);
        assertEquals(3923, chem.nmc.max);
        assertEquals(3920.0, chem.nmc.median, 1e-9);
        assertEquals(Integer.valueOf(5), chem.effectiveSpreadMv());
        assertEquals(Integer.valueOf(648), chem.rawSpreadMv());

        JSONObject data = cellsJson(mv);
        CellsModel cm = CellsModel.from(data);
        assertTrue(cm.mixed);
        assertEquals(104, cm.lfpCount);
        assertEquals(8, cm.nmcCount);

        int lfpHiMarks = 0, lfpLoMarks = 0, nmcHiMarks = 0, nmcLoMarks = 0;
        for (CellsModel.Module mod : cm.modules) {
            for (CellsModel.Tile t : mod.tiles) {
                assertTrue("no cell should be DANGER in healthy AB pack: cell " + t.cell, t.band != CellsModel.DANGER);
                assertEquals(isLynk08Nmc(t.cell), t.nmc);
                if ("\u25b2".equals(t.mark)) { if (t.nmc) nmcHiMarks++; else lfpHiMarks++; }
                if ("\u25bc".equals(t.mark)) { if (t.nmc) nmcLoMarks++; else lfpLoMarks++; }
            }
        }
        // Per-chemistry extremes markers
        assertEquals(1, lfpHiMarks);
        assertEquals(1, lfpLoMarks);
        assertEquals(1, nmcHiMarks);
        assertEquals(1, nmcLoMarks);
        // Cell 1 is 3923 mV (+3 from NCM median 3920 -> WARN, not DANGER); cell 28 is 3918 (-2 -> GOOD)
        assertEquals(CellsModel.WARN, findCell(cm, 1).band);
        assertEquals(3.0, findCell(cm, 1).deviation, 1e-9);
        assertEquals(CellsModel.GOOD, findCell(cm, 28).band);
        assertEquals(-2.0, findCell(cm, 28).deviation, 1e-9);
        assertEquals(CellsModel.GOOD, findCell(cm, 2).band);
        assertEquals("1\u201328 \u00b7 LFP 3276\u20133277 \u00b7 NCM 3918\u20133923 mV", cm.modules.get(0).head);

        // 3D schematic also bands and computes deviations per chemistry
        SchematicData sd = new SchematicData(data);
        assertTrue(sd.cellChemistry.mixed);
        for (int i = 0; i < sd.cellBands.length; i++) {
            assertTrue(sd.cellBands[i] != SchematicReadings.Band.DANGER);
            assertEquals(isLynk08Nmc(i + 1), sd.cellNmc[i]);
        }
        assertEquals(3.0, sd.cellDeviations[0], 1e-9);
        assertEquals(-2.0, sd.cellDeviations[27], 1e-9);
        assertEquals(0.0, sd.cellDeviations[1], 1e-9);
        assertEquals("Cell 1 \u00b7 NCM \u00b7 3.923 V", SchematicReadings.cellTip(1, 3923, true, true));
        assertEquals("Cell 2 \u00b7 LFP \u00b7 3.277 V", SchematicReadings.cellTip(2, 3277, true, false));

        // Chinese strings stay concise
        I18n.setZh(true);
        CellsModel cmZh = CellsModel.from(data);
        assertEquals("1\u201328 \u00b7 \u94c1\u9502 3276\u20133277 \u00b7 \u4e09\u5143 3918\u20133923 mV", cmZh.modules.get(0).head);
        assertEquals("\u5355\u4f53 1 \u00b7 \u4e09\u5143 \u00b7 3.923 V", SchematicReadings.cellTip(1, 3923, true, true));
    }

    @Test
    public void statusFactsAndDataSheetShowEffectiveAndRawSpread() throws Exception {
        int[] mv = lynk08AbVoltages();
        JSONObject data = cellsJson(mv);

        StatusFacts en = StatusFacts.from(data);
        assertTrue(en.mixedCells);
        assertEquals("3923 mV", en.cellMax);
        assertEquals("NCM \u00b7 Cell 1", en.cellMaxNote);
        assertEquals("3275 mV", en.cellMin);
        assertEquals("LFP \u00b7 Cell 75", en.cellMinNote);
        assertEquals("5 mV", en.cellDelta);
        assertEquals(StatusFormat.GOOD, en.deltaLevel);
        assertEquals("LFP 3 \u00b7 NCM 5", en.cellDeltaNote);

        List<DataSheet.Row> rows = DataSheet.rows(data, false);
        DataSheet.Row chemRow = findRow(rows, "Battery chemistry");
        assertNotNull(chemRow);
        assertEquals("Mixed (104 LFP + 8 NCM)", chemRow.value);
        assertTrue(chemRow.how.contains("1, 28, 29, 56, 57, 84, 85, 112"));
        assertEquals("5 mV", findRow(rows, "Cell spread").value);
        assertEquals("648 mV", findRow(rows, "Raw pack spread").value);
        assertEquals("3275\u20133278 mV (\u0394 3)", findRow(rows, "LFP cells").value);
        assertEquals("3918\u20133923 mV (\u0394 5)", findRow(rows, "NCM cells").value);

        I18n.setZh(true);
        StatusFacts zh = StatusFacts.from(data);
        assertEquals("\u4e09\u5143 \u00b7 \u5355\u4f53 1", zh.cellMaxNote);
        assertEquals("\u94c1\u9502 \u00b7 \u5355\u4f53 75", zh.cellMinNote);
        assertEquals("\u94c1\u9502 3 \u00b7 \u4e09\u5143 5", zh.cellDeltaNote);
        List<DataSheet.Row> zhRows = DataSheet.rows(data, true);
        assertEquals("\u6df7\u5408\uff08104 \u94c1\u9502 + 8 \u4e09\u5143\uff09", findRow(zhRows, "\u7535\u6c60\u4f53\u7cfb").value);
        assertEquals("5 mV", findRow(zhRows, "\u5355\u4f53\u538b\u5dee").value);
        assertEquals("648 mV", findRow(zhRows, "\u5168\u5305\u539f\u59cb\u6781\u5dee").value);
    }

    @Test
    public void realFaultsAreNeverHiddenAsMixedChemistry() throws Exception {
        // 1, 2, and 3 overcharged cells on a pure LFP pack must remain single-chemistry DANGER
        for (int badCount = 1; badCount <= 3; badCount++) {
            int[] mv = new int[116];
            Arrays.fill(mv, 3280);
            for (int i = 0; i < badCount; i++) mv[i] = 3950;
            CellChemistry chem = CellChemistry.analyze(mv, null);
            assertFalse("badCount=" + badCount + " must not be mixed", chem.mixed);
            assertNull(CellChemistry.detectPersistableMask(mv));
            CellsModel cm = CellsModel.from(cellsJson(mv));
            assertEquals(CellsModel.DANGER, findCell(cm, 1).band);
        }

        // 4 cells at 3600 mV (still inside LFP range, below 3680 mV NCM floor) must NOT be mixed
        int[] lfpImbalance = new int[116];
        Arrays.fill(lfpImbalance, 3280);
        for (int i = 0; i < 4; i++) lfpImbalance[i] = 3600;
        assertFalse(CellChemistry.analyze(lfpImbalance, null).mixed);

        // Uniform pure NCM pack must NOT be mixed
        int[] pureNmc = new int[100];
        Arrays.fill(pureNmc, 3920);
        pureNmc[0] = 3928;
        assertFalse(CellChemistry.analyze(pureNmc, null).mixed);

        // Evenly degraded / scattered pack must NOT be mixed
        int[] scattered = new int[100];
        for (int i = 0; i < 100; i++) scattered[i] = 3100 + i * 9;
        assertFalse(CellChemistry.analyze(scattered, null).mixed);

        // High low-median (3480 mV) paired with mid high-median (3720 mV) fails full-charge pairing rule
        int[] badPair = new int[100];
        Arrays.fill(badPair, 3480);
        for (int i = 0; i < 8; i++) badPair[i] = 3720;
        assertFalse(CellChemistry.analyze(badPair, null).mixed);
    }

    @Test
    public void singleFaultyCellInsideMixedPackStillFlagsDangerAndDoesNotPersist() throws Exception {
        // Faulty NCM cell spikes to 4180 mV
        int[] spikeNmc = lynk08AbVoltages();
        spikeNmc[0] = 4180;
        assertTrue(CellChemistry.analyze(spikeNmc, null).mixed);
        assertNull("dirty NCM spread must not persist", CellChemistry.detectPersistableMask(spikeNmc));
        CellsModel cm = CellsModel.from(cellsJson(spikeNmc));
        assertEquals(CellsModel.DANGER, findCell(cm, 1).band);
        assertEquals(CellsModel.GOOD, findCell(cm, 28).band);

        // Faulty LFP cell sags to 3100 mV
        int[] sagLfp = lynk08AbVoltages();
        sagLfp[9] = 3100;
        assertTrue(CellChemistry.analyze(sagLfp, null).mixed);
        assertNull("dirty LFP spread must not persist", CellChemistry.detectPersistableMask(sagLfp));
        CellsModel cm2 = CellsModel.from(cellsJson(sagLfp));
        assertEquals(CellsModel.DANGER, findCell(cm2, 10).band);
        assertEquals(CellsModel.GOOD, findCell(cm2, 11).band);

        // Mid-gap outlier cell (cell 28 drops to 3600 mV)
        int[] midGap = lynk08AbVoltages();
        midGap[27] = 3600;
        assertNull(CellChemistry.detectPersistableMask(midGap));
        CellsModel cm3 = CellsModel.from(cellsJson(midGap));
        assertEquals(CellsModel.DANGER, findCell(cm3, 28).band);
    }

    @Test
    public void absoluteSafetyBoundsRespectEachChemistry() {
        int[] mv = lynk08AbVoltages();
        CellChemistry chem = CellChemistry.analyze(mv, null);
        // LFP cell 2: 2800..3650
        assertFalse(chem.outOfBounds(2, 3650, false));
        assertTrue(chem.outOfBounds(2, 3660, false));
        assertTrue(chem.outOfBounds(2, 2790, false));
        // NCM cell 1: 2800..4350
        assertFalse(chem.outOfBounds(1, 4250, true));
        assertFalse(chem.outOfBounds(1, 4350, true));
        assertTrue(chem.outOfBounds(1, 4360, true));
        assertTrue(chem.outOfBounds(1, 2790, true));
    }

    @Test
    public void highSocFullChargeAndMajorityNmcMixedPacksDetectCleanly() {
        // High SOC full charge: LFP at 3490–3510, NCM at 4200–4215
        int[] full = new int[112];
        Arrays.fill(full, 3500);
        full[10] = 3490;
        full[20] = 3510;
        for (int id : LYNK08_NCM_CELLS) full[id - 1] = 4210;
        full[0] = 4215;
        full[27] = 4200;
        CellChemistry fullChem = CellChemistry.analyze(full, null);
        assertTrue(fullChem.mixed);
        assertEquals(Integer.valueOf(20), fullChem.effectiveSpreadMv());
        assertNotNull(CellChemistry.detectPersistableMask(full));

        // Majority-NCM pack: 60 NCM + 40 LFP
        int[] majNmc = new int[100];
        for (int i = 0; i < 40; i++) majNmc[i] = 3280 + (i % 3);
        for (int i = 40; i < 100; i++) majNmc[i] = 3900 + (i % 4);
        CellChemistry majChem = CellChemistry.analyze(majNmc, null);
        assertTrue(majChem.mixed);
        assertEquals(40, majChem.lfp.count);
        assertEquals(60, majChem.nmc.count);
        assertEquals(Integer.valueOf(3), majChem.effectiveSpreadMv());
    }

    @Test
    public void persistedMaskSurvivesLowSocCrossoverPartialFramesAndLogs() throws Exception {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        VehicleProfile.observeCellVoltages(lynk08AbVoltages());
        assertTrue(VehicleProfile.isMixedPack());
        assertEquals(112, VehicleProfile.mixedCellCount());
        assertEquals(104, VehicleProfile.mixedLfpCount());
        assertEquals(8, VehicleProfile.mixedNmcCount());

        // Low SOC crossover: NCM dips BELOW LFP (3140–3144 mV vs LFP 3196–3198 mV)
        int[] lowSoc = new int[112];
        Arrays.fill(lowSoc, 3197);
        lowSoc[5] = 3196;
        lowSoc[6] = 3198;
        for (int i = 0; i < LYNK08_NCM_CELLS.length; i++) {
            lowSoc[LYNK08_NCM_CELLS[i] - 1] = 3140 + (i % 5);
        }
        CellChemistry lowChem = CellChemistry.analyze(lowSoc, VehicleProfile.mixedNmcMask(112));
        assertTrue(lowChem.mixed);
        assertTrue(lowChem.persisted);
        assertEquals(Integer.valueOf(4), lowChem.effectiveSpreadMv());

        CellsModel cm = CellsModel.from(cellsJson(lowSoc));
        for (CellsModel.Module mod : cm.modules) {
            for (CellsModel.Tile t : mod.tiles) {
                assertTrue("cell " + t.cell + " should not be DANGER at low SOC", t.band != CellsModel.DANGER);
            }
        }

        // Partial startup frame (only module P1: cells 1..28, 2 NCM + 26 LFP)
        Map<Integer, Integer> p1 = new LinkedHashMap<>();
        for (int c = 1; c <= 28; c++) p1.put(c, lowSoc[c - 1]);
        CellChemistry partial = CellChemistry.analyze(p1, 112, VehicleProfile.mixedNmcMask(112));
        assertTrue(partial.mixed);
        assertEquals(26, partial.lfp.count);
        assertEquals(2, partial.nmc.count);

        // Mismatched cell count ignores persisted mask
        assertNull(VehicleProfile.mixedNmcMask(118));

        // TcamSnapshot & BatteryLogger use same-chemistry worst spread
        TcamSnapshot.Builder tb = new TcamSnapshot.Builder(1000L);
        tb.cellVoltagesMv = lynk08AbVoltages();
        assertEquals(5.0, tb.build().cellDiffMv(), 1e-9);

        List<VehicleBatteryReader.CellSample> samples = new ArrayList<>();
        for (int i = 0; i < lowSoc.length; i++) samples.add(new VehicleBatteryReader.CellSample(i + 1, 0, 0, lowSoc[i], 0));
        assertEquals(Long.valueOf(4L), BatteryLogger.cellDiffMv(samples, 3198L, 3140L));

        // Before per-cell samples arrive on a known mixed pack, logger omits cell_diff_mv instead of logging raw scalar gap
        assertNull(BatteryLogger.cellDiffMv(new ArrayList<>(), 3923L, 3275L));

        // StatusFacts scalar BMS fallback on known mixed pack (even when expectedCellCount matches persisted 112)
        StatusFacts fallback = StatusFacts.from(new JSONObject(
                "{\"streamConnected\":true,\"expectedCellCount\":112,\"cellMaxV\":3.923,\"cellMinV\":3.275,\"cells\":[]}"));
        assertFalse(fallback.mixedCells);
        assertEquals("648 mV", fallback.cellDelta);
        assertEquals("Raw \u00b7 BMS", fallback.cellDeltaNote);
        assertEquals(StatusFormat.GOOD, fallback.deltaLevel);

        List<DataSheet.Row> fallbackRows = DataSheet.rows(new JSONObject(
                "{\"streamConnected\":true,\"expectedCellCount\":112,\"cellMaxV\":3.923,\"cellMinV\":3.275,\"cells\":[]}"), false);
        assertEquals("648 mV", findRow(fallbackRows, "Raw pack spread").value);
        assertNull(findRow(fallbackRows, "Cell spread"));
    }

    @Test
    public void weightedNominalKwhAndClearOnE245MixedPack() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08_2026);
        VehicleProfile.observeCells(112);
        VehicleProfile.observeCapacity(60.3);
        // Simulate scalar cellMaxV arriving first and flipping nmc = true
        VehicleProfile.observeCellMax(3.923);
        assertTrue(VehicleProfile.nmcPack());

        // Full bimodal frame overrides uniform NMC with exact weighted nominal kWh
        VehicleProfile.observeCellVoltages(lynk08AbVoltages());
        assertTrue(VehicleProfile.isMixedPack());
        assertFalse(VehicleProfile.nmcPack());
        assertFalse(VehicleProfile.hasLfpReference());
        double expectedKwh = (104 * 3.2 + 8 * 3.65) * 60.3 / 1000.0;
        assertEquals(expectedKwh, VehicleProfile.nominalKwh(112, 60.3), 1e-9);

        VehicleProfile.clearMixedPack();
        assertFalse(VehicleProfile.isMixedPack());
        assertFalse(VehicleProfile.nmcPack());
        assertTrue(VehicleProfile.hasLfpReference());
    }

    @Test
    public void maskEncodingDecodingAndSingleChemistryModuleHeaders() throws Exception {
        boolean[] mask = CellChemistry.detectPersistableMask(lynk08AbVoltages());
        assertNotNull(mask);
        String encoded = CellChemistry.encodeMask(112, mask);
        assertEquals("112:1,28,29,56,57,84,85,112", encoded);
        assertEquals("1, 28, 29, 56, 57, 84, 85, 112", CellChemistry.formatCellList(mask, 112));
        assertTrue(Arrays.equals(mask, CellChemistry.decodeMask(encoded)));

        // Contiguous 12-cell NCM run uses range notation
        boolean[] run = new boolean[101];
        for (int c = 1; c <= 12; c++) run[c] = true;
        assertEquals("100:1-12", CellChemistry.encodeMask(100, run));
        assertEquals("1\u201312", CellChemistry.formatCellList(run, 100));
        assertTrue(Arrays.equals(run, CellChemistry.decodeMask("100:1-12")));

        // Malformed inputs rejected
        assertNull(CellChemistry.decodeMask(null));
        assertNull(CellChemistry.decodeMask(""));
        assertNull(CellChemistry.decodeMask("10:1,2,3,4"));
        assertNull(CellChemistry.decodeMask("100:1,2,3")); // < 4 NCM cells
        assertNull(CellChemistry.decodeMask("100:1-100")); // 0 LFP cells
        assertNull(CellChemistry.decodeMask("100:12-5"));  // reversed range
        assertNull(CellChemistry.decodeMask("100:1,2,3,101")); // out of bounds

        // Module with all NCM cells in P1 and all LFP cells in P2..P4 formats single-chemistry headers cleanly
        int[] blockNmc = new int[112];
        Arrays.fill(blockNmc, 3280);
        for (int c = 1; c <= 28; c++) blockNmc[c - 1] = 3920;
        CellsModel cm = CellsModel.from(cellsJson(blockNmc));
        assertEquals("cells 1\u201328 \u00b7 NCM 3920\u20133920 mV \u00b7 avg 3920", cm.modules.get(0).head);
        assertEquals("cells 85\u2013112 \u00b7 LFP 3280\u20133280 mV \u00b7 avg 3280", cm.modules.get(1).head);
    }
}
