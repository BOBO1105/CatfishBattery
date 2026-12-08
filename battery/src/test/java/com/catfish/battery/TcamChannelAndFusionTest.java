package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Unit tests for dynamic TCAM SSH detection, pure-JVM bigdata parsing, and telemetry fusion. */
public class TcamChannelAndFusionTest {

    @Test public void bannerDistinguishesTcamOpenSshFromMasterDropbear() {
        assertTrue(TcamProbe.isTcamSshBanner("SSH-2.0-OpenSSH_7.8"));
        assertTrue(TcamProbe.isTcamSshBanner("SSH-2.0-OpenSSH_8.9p1\r\n"));
        assertFalse(TcamProbe.isTcamSshBanner("SSH-2.0-dropbear_2020.81"));
        assertFalse(TcamProbe.isTcamSshBanner("HTTP/1.1 400 Bad Request"));
        assertFalse(TcamProbe.isTcamSshBanner(""));
        assertFalse(TcamProbe.isTcamSshBanner(null));
    }

    @Test public void directBannerProbeMatchesMockOpenSshAndRejectsDropbear() throws Exception {
        try (ServerSocket ss = new ServerSocket(0)) {
            int port = ss.getLocalPort();
            Thread t = new Thread(() -> {
                try (Socket c = ss.accept()) {
                    OutputStream os = c.getOutputStream();
                    os.write("SSH-2.0-OpenSSH_7.8\r\n".getBytes(StandardCharsets.US_ASCII));
                    os.flush();
                } catch (Exception ignored) { }
            });
            t.start();
            TcamProbe.Result res = TcamProbe.probeDirect("127.0.0.1", port);
            t.join(1000);
            assertTrue(res.detected);
            assertEquals("SSH-2.0-OpenSSH_7.8", res.banner);
        }

        try (ServerSocket ss = new ServerSocket(0)) {
            int port = ss.getLocalPort();
            Thread t = new Thread(() -> {
                try (Socket c = ss.accept()) {
                    OutputStream os = c.getOutputStream();
                    os.write("SSH-2.0-dropbear_2020.81\r\n".getBytes(StandardCharsets.US_ASCII));
                    os.flush();
                } catch (Exception ignored) { }
            });
            t.start();
            TcamProbe.Result res = TcamProbe.probeDirect("127.0.0.1", port);
            t.join(1000);
            assertFalse(res.detected);
        }
    }

    @Test public void parsesRealDx11TmpfsCaptureAndSchemas() {
        String schemaStdout = "@@SA\n"
                + "f0\nhvBattSoc\nhvBattUDc\n"
                + "@@SN\n"
                + "hvBattT\nhvAuxActPwr\nacEgyDistbn\nthmEgyDistbn\nhvConvPwrAct\n"
                + "@@SM\n"
                + "battIRaw\nbattTRaw\nbattSocRaw\nbattRRaw\nbkpOfDstTrvld\nvehBattU\n"
                + "@@SM15\n"
                + "battTiInSrvRaw\nbattCpEstimdRaw\nbattCpRel\ntotDstTrvld\n"
                + "@@SN15\n"
                + "hvBattEgyAvlDcha1\nhvBattEgyAvlChrg1\nhvBattCap\nhvIsoR\nhvBattBalFlg\n"
                + "@@SA15\n"
                + "hvBattCooltT\nhvBattCooltOutletT\nhvBattEgyCdn\n"
                + "@@END\n";
        TcamParser.Schemas schemas = TcamParser.parseSchemasOutput(schemaStdout);
        assertTrue(schemas.hasAny());

        // Build realistic 12-cell subset matching DX11 hvbattVoltage_event_up format
        StringBuilder cellsLine = new StringBuilder();
        cellsLine.append("0,1,15,1,12,1,3962,1,1,1,15,1,7,1,4137,1,2,1,15,1,12,1,4120,1");
        for (int c = 1; c <= 12; c++) {
            int mv = c == 7 ? 4137 : c == 12 ? 4120 : 4130;
            cellsLine.append(',').append(c + 2).append(",1,15,1,").append(c).append(",1,").append(mv).append(",1");
        }
        cellsLine.append(';');

        String pollStdout = "@@V\n"
                + "1,1;\n1,1;\n16388,1;\n1,1;\n1,1;\n12,1;\n3962,1;\n7,1;\n4137,1;\n12,1;\n4120,1;\n15\n"
                + cellsLine + "\n"
                + "@@T\n"
                + "1,1;\n1,1;\n4,1;\n1,1;\n1,1;\n4\n"
                + "1,1,64,1,4,1,61,1,1,1,61,1,2,1,64,1,4,1,61,1,1,1,62,1,3,1,64,1,4,1,61,1,1,1,63,1,4,1,64,1,4,1,61,1,1,1,64,1;\n"
                + "@@C\n"
                + "1,1;\n24,1;\n09UPZ93W000011DA91110006,1;\n"
                + "@@A\n"
                + "truncated_junk;1796658912;0,1;1719,1;1584,1;1752;\n"
                + "@@N\n"
                + "1796658912;240,1,223,1,212,1;15,1;10,1;5,1;15,1;32562;\n"
                + "@@M\n"
                + "1796659602;32780,1;310,1;1000,1;56,1;73438,1;140,1,3,1;51829;\n"
                + "@@M15\n"
                + "1796659600;412,1;65,1;94,1;734385,1;12345;\n"
                + "@@N15\n"
                + "1796659600;1600,1;350,1;1085,1;5000,1;1,1;9999;\n"
                + "@@A15\n"
                + "1796659600;820,1;830,1;191,1;7777;\n"
                + "@@END\n";

        long now = 1_796_659_610_000L;
        TcamSnapshot snap = TcamParser.parsePollOutput(pollStdout, schemas, now);
        assertTrue(snap.hasAny());
        assertEquals(12, snap.cellCount());
        assertEquals(4.137, snap.cellMaxV(), 1e-6);
        assertEquals(4.120, snap.cellMinV(), 1e-6);
        assertEquals(7, snap.cellMaxNo);
        assertEquals(396.2, snap.packVoltageV, 1e-6);
        assertEquals(0.8, snap.packCurrentA, 1e-6);
        assertEquals(4, snap.tempSensorCount());
        assertEquals(21.0, snap.packTempsC[0], 1e-6);
        assertEquals(24.0, snap.packTempsC[3], 1e-6);
        assertEquals(24.0, snap.hvTempMaxC, 1e-6);
        assertEquals(22.3, snap.hvTempAvgC, 1e-6);
        assertEquals(21.2, snap.hvTempMinC, 1e-6);
        assertEquals("09UPZ93W000011DA91110006", snap.batteryCode);
        assertEquals(85.95, snap.bmsSocPct, 1e-6);
        assertEquals(300.0, snap.dcdcPowerW, 1e-6);
        assertEquals(300.0, snap.hvAuxPowerW, 1e-6);
        assertEquals(200.0, snap.cabinThermW, 1e-6);
        assertEquals(100.0, snap.battThermW, 1e-6);
        assertEquals(14.0, snap.lvVoltageV, 1e-6);
        assertEquals(100.0, snap.lvSocPct, 1e-6);
        assertEquals(0.19, snap.lvCurrentA, 1e-6);
        assertEquals(27.0, snap.lvTempC, 1e-6);
        assertEquals(5.6, snap.lvResistanceMohm, 1e-6);
        assertEquals(412, snap.lvServiceDays);
        assertEquals(65.0, snap.lvCapacityAh, 1e-6);
        assertEquals(0.94, snap.lvRelCapacityCn, 1e-6);
        assertEquals(73438.5, snap.odometerKm, 1e-6);
        assertEquals(32000.0, snap.energyLeftWh, 1e-6);
        assertEquals(7000.0, snap.energyRoomWh, 1e-6);
        assertEquals(108.5, snap.hvBattCapAh, 1e-6);
        assertEquals(95.5, snap.sohPct, 1e-6);
        assertEquals(22.0, snap.hvCoolantInC, 1e-6);
        assertEquals(23.0, snap.hvCoolantOutC, 1e-6);
        assertEquals(5000.0, snap.hvIsoRKohm, 1e-6);
        assertEquals(1, snap.hvBattBalFlg);

        // Slow 15 s fields survive a subsequent fast 5 s poll that omits M15/N15/A15
        TcamSnapshot fastOnly = new TcamSnapshot.Builder(now + 5_000L).build().mergeSlowFrom(snap);
        assertEquals(412, fastOnly.lvServiceDays);
        assertEquals(32000.0, fastOnly.energyLeftWh, 1e-6);
        assertEquals(95.5, fastOnly.sohPct, 1e-6);
        assertEquals(22.0, fastOnly.hvCoolantInC, 1e-6);
        assertEquals("09UPZ93W000011DA91110006", fastOnly.batteryCode);
    }

    @Test public void fusionEnrichesDx11SnapshotAndNeverOverridesDoipCells() throws Exception {
        long now = 1_796_659_610_000L;
        TcamSnapshot.Builder b = new TcamSnapshot.Builder(now);
        b.bmsSocPct = 85.95;
        b.packVoltageV = 396.2;
        b.packCurrentA = 0.8;
        b.cellVoltagesMv = new int[] { 4130, 4131, 4129, 4132, 4133, 4135, 4137, 4128, 4125, 4120 };
        b.cellMaxNo = 7;
        b.packTempsC = new double[] { 21, 22, 23, 24 };
        b.hvTempAvgC = 22.3;
        b.hvTempMaxC = 24.0;
        b.hvTempMinC = 21.2;
        b.lvVoltageV = 14.0;
        b.lvSocPct = 100.0;
        b.lvTempC = 27.0;
        b.lvResistanceMohm = 5.6;
        b.lvServiceDays = 412;
        b.dcdcPowerW = 300.0;
        b.batteryCode = "09UPZ93W000011DA91110006";
        TcamSnapshot snap = b.build();

        JSONObject dx11Base = new JSONObject()
                .put("streamConnected", true)
                .put("soc", 86.0)
                .put("cells", new JSONArray())
                .put("cellTemps", new JSONArray())
                .put("signals", new JSONObject())
                .put("vehicle", new JSONObject().put("seenCells", 0));

        TcamFusion.apply(dx11Base, snap, now + 1000L);
        assertEquals(10, dx11Base.getJSONArray("cells").length());
        assertEquals(4, dx11Base.getJSONArray("cellTemps").length());
        assertEquals(396.2, dx11Base.getDouble("battVoltageV"), 1e-6);
        assertEquals(0.8, dx11Base.getDouble("battCurrentA"), 1e-6);
        assertEquals(14.0, dx11Base.getDouble("lvBatteryV"), 1e-6);
        assertEquals(100.0, dx11Base.getDouble("socRaw"), 1e-6);
        assertEquals(85.95, dx11Base.getJSONObject("signals").getJSONObject("SOC_BMS").getDouble("v"), 1e-6);
        assertEquals("TCAM SSH", dx11Base.getJSONObject("telemetrySources").getString("cells"));

        // SchematicData picks up 12 V temperature & service days from TCAM
        SchematicData sd = new SchematicData(dx11Base);
        assertTrue(sd.showLvSoc);
        assertEquals(10, sd.cellCount);
        assertEquals("27.0 °C", sd.lvHealthMain);
        assertTrue(sd.lvHealthSub.contains("412"));

        // CellsModel renders all TCAM cells & temperature sensors on DX11
        CellsModel cm = CellsModel.from(dx11Base);
        assertEquals(4, cm.modules.size());
        assertEquals(4, cm.sensors.size());
        assertEquals("21 °C", cm.sensors.get(0).text);

        // StatusFacts upgrades from compact hybrid summary to detailed cell/temp facts
        StatusFacts sf = StatusFacts.from(dx11Base);
        assertFalse(sf.hybridSummary);
        assertEquals("4137 mV", sf.cellMax);
        assertEquals("4120 mV", sf.cellMin);
        assertEquals("17 mV", sf.cellDelta);
        assertEquals("24 °C", sf.tempMax);
        assertEquals("21 °C", sf.tempMin);

        // DataSheet includes the TCAM group with battery traceability code
        List<DataSheet.Row> rows = DataSheet.rows(dx11Base, false);
        boolean foundCode = false;
        for (DataSheet.Row r : rows) {
            if ("09UPZ93W000011DA91110006".equals(r.value)) foundCode = true;
        }
        assertTrue("DataSheet should include TCAM battery traceability code", foundCode);

        // Existing DoIP cells must NOT be overwritten by TCAM
        JSONObject withDoip = new JSONObject()
                .put("streamConnected", true)
                .put("telemetrySources", new JSONObject().put("cells", "DoIP BECM 4B2B"))
                .put("cells", new JSONArray().put(new JSONObject().put("cell", 1).put("millivolts", 3310)));
        TcamFusion.apply(withDoip, snap, now + 1000L);
        assertEquals(1, withDoip.getJSONArray("cells").length());
        assertNotNull(withDoip.optJSONObject("tcam"));
    }

    @Test
    public void tcamSohRecordsToHealthAndIsolatesFromNonTcam() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("tcam-soh-test").toFile();
        try {
            long t0 = 1_796_661_000_000L;
            SohRecorder rec = new SohRecorder(dir, () -> SohRecorder.GEAR_PARK, () -> Double.NaN);
            assertTrue(rec.recordTcam(t0, 95.5, 73438.0, 17.0));
            assertFalse("Same SOH within 24h should not duplicate", rec.recordTcam(t0 + 60_000L, 95.5, 73440.0, 18.0));
            assertTrue("Changed SOH should record", rec.recordTcam(t0 + 120_000L, 95.0, 73500.0, 19.0));

            // Reload from disk and verify TCAM source tag survives restart
            SohRecorder reloaded = new SohRecorder(dir, () -> SohRecorder.GEAR_PARK, () -> Double.NaN);
            assertEquals(2, reloaded.entries().size());
            assertEquals(SohRecorder.TCAM, reloaded.entries().get(0).source);
            assertEquals(95.5, reloaded.entries().get(0).pct, 1e-6);
            assertEquals(73438.0, reloaded.entries().get(0).km, 1e-6);
            assertEquals(17.0, reloaded.entries().get(0).cellDiffMv, 1e-6);

            // HealthModel isolates TCAM rows from CANSPI rows (no source mixing)
            java.util.List<SohRecorder.Entry> mixed = new java.util.ArrayList<>();
            mixed.add(new SohRecorder.Entry(t0 - 86_400_000L, 99.0, SohRecorder.CANSPI, 70000.0, 5.0));
            mixed.addAll(reloaded.entries());
            HealthModel hm = HealthModel.from(mixed, t0 + 200_000L, java.util.TimeZone.getTimeZone("UTC"));
            assertEquals(95.0, hm.latest, 1e-6);
            assertEquals(2, hm.pctsAll.length);
            assertEquals("TCAM SSH", hm.source);

            // Storage folders isolate TCAM and non-TCAM histories
            assertEquals("battery-history-dx11",
                    BatteryDataHub.historyFolder(VehicleProfile.Route.DX11, "com.catfish.battery", false));
            assertEquals("battery-history-dx11-tcam",
                    BatteryDataHub.historyFolder(VehicleProfile.Route.DX11, "com.catfish.battery", true));

            // Adaptive Health & Cells visibility tracks TCAM toggle cleanly on DX11
            VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
            TcamChannel.resetForTest();
            assertFalse(VehicleProfile.showsHealthPage());
            assertFalse(VehicleProfile.showsCellsView());

            TcamSnapshot.Builder sb = new TcamSnapshot.Builder(System.currentTimeMillis());
            sb.cellVoltagesMv = new int[] { 4120, 4121, 4122, 4123, 4124, 4125, 4126, 4127, 4128, 4129 };
            sb.sohPct = 95.5;
            TcamChannel.setActiveForTest(true, sb.build());
            assertTrue(TcamChannel.isActive());
            assertTrue(VehicleProfile.showsHealthPage());
            assertTrue(VehicleProfile.showsCellsView());

            TcamChannel.setActiveForTest(false, null);
            assertFalse(TcamChannel.isActive());
            assertNull(TcamChannel.latestFresh());
            assertFalse(VehicleProfile.showsHealthPage());
            assertFalse(VehicleProfile.showsCellsView());
        } finally {
            TcamChannel.resetForTest();
            VehicleProfile.reset();
            for (java.io.File f : dir.listFiles() == null ? new java.io.File[0] : dir.listFiles()) f.delete();
            dir.delete();
        }
    }

    @Test
    public void z20TransientCellsAnd24TempsCarryOverAndRender() throws Exception {
        try {
            VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_Z20);
            long t0 = System.currentTimeMillis() - 6_000L;
            int[] cells132 = new int[132];
            for (int i = 0; i < 132; i++) cells132[i] = i == 129 ? 3329 : i == 18 ? 3327 : 3328;
            double[] temps24 = new double[24];
            for (int i = 0; i < 24; i++) temps24[i] = 32.0 + (i % 4);

            TcamSnapshot.Builder caughtB = new TcamSnapshot.Builder(t0);
            caughtB.cellVoltagesMv = cells132;
            caughtB.cellMaxNo = 130;
            caughtB.cellMinNo = 19;
            caughtB.packTempsC = temps24;
            caughtB.sohPct = 92.0;
            caughtB.hvCoolantInC = 31.3;
            caughtB.hvCoolantOutC = 30.2;
            caughtB.batteryCode = "0N1PB1JE0000W7F2T0000039";
            caughtB.bmsSocPct = 70.80;
            caughtB.packVoltageV = 440.5;
            caughtB.packCurrentA = 3.4;
            TcamSnapshot caught = caughtB.build();

            // Subsequent fast 5 s poll misses transient /tmp/hvbattVoltage_event_up & /tmp/hvbattTemp_event_up:
            // mergeSlowFrom carries over the 132 cells & 24 temps within TRANSIENT_CELL_CARRY_MS.
            TcamSnapshot.Builder fast5s = new TcamSnapshot.Builder(t0 + 5_000L);
            fast5s.bmsSocPct = 70.75;
            fast5s.packVoltageV = 440.4;
            fast5s.packCurrentA = 3.2;
            TcamSnapshot carried = fast5s.build().mergeSlowFrom(caught);
            assertEquals(132, carried.cellCount());
            assertEquals(24, carried.tempSensorCount());
            assertEquals(92.0, carried.sohPct, 1e-6);
            assertEquals(31.3, carried.hvCoolantInC, 1e-6);
            assertEquals(t0, carried.cellsAtMs);

            // A newer catch supersedes the older carried-over cells
            int[] newerCells = cells132.clone();
            newerCells[129] = 3331;
            TcamSnapshot.Builder newerCaughtB = new TcamSnapshot.Builder(t0 + 30_000L);
            newerCaughtB.cellVoltagesMv = newerCells;
            newerCaughtB.cellMaxNo = 130;
            newerCaughtB.cellMinNo = 19;
            newerCaughtB.packTempsC = temps24;
            TcamSnapshot refreshed = carried.mergeSlowFrom(newerCaughtB.build());
            assertEquals(3.331, refreshed.cellMaxV(), 1e-6);
            assertEquals(t0 + 30_000L, refreshed.cellsAtMs);

            // Expired transient cells (> TRANSIENT_CELL_CARRY_MS) are NOT carried over
            TcamSnapshot expired = new TcamSnapshot.Builder(t0 + TcamSnapshot.TRANSIENT_CELL_CARRY_MS + 1000L)
                    .build().mergeSlowFrom(caught);
            assertEquals(0, expired.cellCount());
            assertEquals(0, expired.tempSensorCount());
            assertEquals(92.0, expired.sohPct, 1e-6); // slow 15s SOH still carries over

            // Fusion + CellsModel + StatusFacts on LYNK_Z20 with 132 LFP cells & 24 temp sensors
            TcamChannel.setActiveForTest(true, carried);
            assertTrue(VehicleProfile.showsCellsView());
            assertTrue(VehicleProfile.showsHealthPage());

            JSONObject z20Base = new JSONObject()
                    .put("streamConnected", true)
                    .put("soc", 71.0)
                    .put("cells", new JSONArray())
                    .put("cellTemps", new JSONArray())
                    .put("signals", new JSONObject())
                    .put("vehicle", new JSONObject().put("seenCells", 0));
            TcamFusion.apply(z20Base, carried, t0 + 6_000L);
            assertEquals(132, z20Base.getJSONArray("cells").length());
            assertEquals(24, z20Base.getJSONArray("cellTemps").length());
            assertEquals(92.0, z20Base.getJSONObject("soh").getDouble("pct"), 1e-6);
            assertEquals("tcam", z20Base.getJSONObject("soh").getString("source"));

            CellsModel cm = CellsModel.from(z20Base);
            assertEquals(4, cm.modules.size());
            assertEquals(33, cm.modules.get(0).tiles.size());
            assertEquals(24, cm.sensors.size());

            StatusFacts sf = StatusFacts.from(z20Base);
            assertFalse(sf.hybridSummary);
            assertEquals("3329 mV", sf.cellMax);
            assertEquals("3327 mV", sf.cellMin);
            assertEquals("2 mV", sf.cellDelta);
            assertEquals("35 °C", sf.tempMax);
            assertEquals("32 °C", sf.tempMin);
        } finally {
            TcamChannel.resetForTest();
            VehicleProfile.reset();
        }
    }

    @Test
    public void reportedCapacityLabelsHvBattCapSourceAndExtendedTcamCheckup() throws Exception {
        try {
            VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_Z20);
            String schemaStdout = "@@SN\n"
                    + "uDcDcActHiSide\n"
                    + "@@SM15\n"
                    + "battTiInSrvRaw\nbattCpEstimdRaw\nbattCpRel\n"
                    + "@@SN15\n"
                    + "hvBattEgyAvlDcha1\nhvBattEgyAvlChrg1\nhvBattCap\nhvIsoR\nhvBattBalFlg\ntotChrgCap\ntotDchaCap\ntotChrgEgy\ntotDchaEgy\n"
                    + "@@SA15\n"
                    + "hvBattCooltT\nhvBattCooltOutletT\nhvBattEgyCdn\nhvBattPwrCdn\n"
                    + "@@END\n";
            TcamParser.Schemas schemas = TcamParser.parseSchemasOutput(schemaStdout);
            String pollStdout = "@@C\n1,1;\n24,1;\n0N1PB1JE0000W7F2T0000039,1;\n"
                    + "@@N\n1796659600;3518,1;1000;\n"
                    + "@@M15\n1796659600;569,1;36,1;94,1;1000;\n"
                    + "@@N15\n1796659600;1965,1;935,1;1501,1;20000,1;0,1;2207089,1;2203970,1;8463992,1;7943331,1;1000;\n"
                    + "@@A15\n1796659600;928,1;916,1;184,1;192,1;1000;\n"
                    + "@@END\n";
            long now = System.currentTimeMillis();
            TcamSnapshot parsed = TcamParser.parsePollOutput(pollStdout, schemas, now);
            assertEquals(92.0, parsed.sohPct, 1e-6);
            assertEquals(96.0, parsed.sohPowerPct, 1e-6);
            assertEquals(22070.89, parsed.totChrgCapAh, 1e-6);
            assertEquals(22039.70, parsed.totDchaCapAh, 1e-6);
            assertEquals(8463992.0, parsed.totChrgEgyWh, 1e-6);
            assertEquals(7943331.0, parsed.totDchaEgyWh, 1e-6);
            assertEquals(146.8, parsed.equivCycles(), 1e-6);
            assertEquals(439.8, parsed.dcBusVoltageV, 1e-6);
            assertEquals(0.94, parsed.lvRelCapacityCn, 1e-6);
            assertTrue(parsed.hasCheckupMetrics());
            assertFalse(new TcamSnapshot.Builder(now).build().hasCheckupMetrics());

            // Slow carry-over preserves sohPowerPct, throughput counters and lvRelCapacityCn
            TcamSnapshot carried = new TcamSnapshot.Builder(now + 5_000L).build().mergeSlowFrom(parsed);
            assertEquals(96.0, carried.sohPowerPct, 1e-6);
            assertEquals(22039.70, carried.totDchaCapAh, 1e-6);
            assertEquals(146.8, carried.equivCycles(), 1e-6);
            assertEquals(0.94, carried.lvRelCapacityCn, 1e-6);
            assertEquals(96.0, carried.toJson(now + 5_000L).getDouble("sohPowerPct"), 1e-6);
            assertEquals(146.8, carried.toJson(now + 5_000L).getDouble("equivCycles"), 1e-6);

            // Fusion backfills vehicle.ah and sets telemetrySources.hvBattCap
            JSONObject root = new JSONObject()
                    .put("streamConnected", true)
                    .put("soc", 69.0)
                    .put("cells", new JSONArray())
                    .put("cellTemps", new JSONArray())
                    .put("signals", new JSONObject())
                    .put("vehicle", new JSONObject().put("seenCells", 0).put("reportedKwh", 66.01));
            TcamFusion.apply(root, parsed, now + 1000L);
            assertEquals(150.1, root.getJSONObject("vehicle").getDouble("ah"), 1e-6);
            assertEquals("TCAM SSH newenergy_15s", root.getJSONObject("telemetrySources").getString("hvBattCap"));

            // Existing hvBattCap source is NOT overwritten when vehicle.ah is already populated
            JSONObject rootWithVhalAh = new JSONObject()
                    .put("streamConnected", true)
                    .put("telemetrySources", new JSONObject().put("hvBattCap", "EVCC · VHAL"))
                    .put("vehicle", new JSONObject().put("ah", 150.1));
            TcamFusion.apply(rootWithVhalAh, parsed, now + 1000L);
            assertEquals("EVCC · VHAL", rootWithVhalAh.getJSONObject("telemetrySources").getString("hvBattCap"));

            // StatusFacts uses "of reported" instead of "of nominal" on reportsPackCapacity() vehicles
            StatusFacts sf = StatusFacts.from(root);
            assertEquals("88 % of reported · SOH 92.0 %", sf.usableNote);

            // DataSheet uses "Usable vs reported", shows aligned Capacity source, and includes SOH-P & cycle rows
            List<DataSheet.Row> rows = DataSheet.rows(root, false);
            DataSheet.Row usableVsReported = null, capRow = null, sohpRow = null, cycRow = null, relCapRow = null, dcBusRow = null;
            for (DataSheet.Row r : rows) {
                if ("Usable vs reported".equals(r.item)) usableVsReported = r;
                if ("Capacity".equals(r.item)) capRow = r;
                if ("Power fade (SOH-P)".equals(r.item)) sohpRow = r;
                if ("Equivalent full cycles".equals(r.item)) cycRow = r;
                if ("12 V relative capacity".equals(r.item)) relCapRow = r;
                if ("DC-DC HV bus voltage".equals(r.item)) dcBusRow = r;
                assertFalse("reportsPackCapacity car should not emit Usable vs nominal",
                        "Usable vs nominal".equals(r.item));
            }
            assertNotNull(usableVsReported);
            assertEquals("87.9 %", usableVsReported.value);
            assertNotNull(capRow);
            assertEquals("TCAM SSH newenergy_15s", capRow.source);
            assertNotNull(sohpRow);
            assertEquals("96.0 %", sohpRow.value);
            assertNotNull(cycRow);
            assertEquals("146.8 cycles", cycRow.value);
            assertNotNull(relCapRow);
            assertEquals("94 %", relCapRow.value);
            assertNotNull(dcBusRow);
            assertEquals("439.8 V", dcBusRow.value);
        } finally {
            TcamChannel.resetForTest();
            VehicleProfile.reset();
        }
    }
}
