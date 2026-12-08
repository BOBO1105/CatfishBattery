package com.catfish.battery;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JVM parser for Geely/Lynk TCAM bigdata RAM snapshots (/tmp/*_up) and self-describing schemas (/oemdata/bigdata/*).
 * Field scalings are verified against Geely DBC (CanSpiDecoder) and live DX11 TCAM captures.
 */
final class TcamParser {
    private TcamParser() { }

    static final class Schemas {
        final Map<String, Integer> aic1s;
        final Map<String, Integer> newenergy1s;
        final Map<String, Integer> vmm1s;
        final Map<String, Integer> vmm15s;
        final Map<String, Integer> newenergy15s;
        final Map<String, Integer> aic15s;

        Schemas(Map<String, Integer> aic1s, Map<String, Integer> newenergy1s, Map<String, Integer> vmm1s,
                Map<String, Integer> vmm15s, Map<String, Integer> newenergy15s, Map<String, Integer> aic15s) {
            this.aic1s = aic1s;
            this.newenergy1s = newenergy1s;
            this.vmm1s = vmm1s;
            this.vmm15s = vmm15s;
            this.newenergy15s = newenergy15s;
            this.aic15s = aic15s;
        }

        boolean hasAny() {
            return !aic1s.isEmpty() || !newenergy1s.isEmpty() || !vmm1s.isEmpty();
        }
    }

    /** Parses one /oemdata/bigdata/<name> schema file (one field name per line) into name -> 0-based index. */
    static Map<String, Integer> parseSchema(String text) {
        Map<String, Integer> map = new HashMap<>();
        if (text == null || text.isEmpty()) return map;
        int idx = 0;
        for (String line : text.split("\\r?\\n")) {
            String key = line.trim();
            if (key.isEmpty()) continue;
            map.put(key, idx++);
        }
        return map;
    }

    /** Splits a framed multi-section SSH stdout dump ("@@TAG\n...") into tag -> body map. */
    static Map<String, String> splitSections(String stdout) {
        Map<String, String> out = new HashMap<>();
        if (stdout == null || stdout.isEmpty()) return out;
        String current = null;
        StringBuilder buf = new StringBuilder();
        for (String rawLine : stdout.split("\\r?\\n", -1)) {
            if (rawLine.startsWith("@@")) {
                if (current != null) out.put(current, buf.toString());
                String tag = rawLine.substring(2).trim();
                current = "END".equals(tag) ? null : tag;
                buf.setLength(0);
            } else if (current != null) {
                if (buf.length() > 0) buf.append('\n');
                buf.append(rawLine);
            }
        }
        if (current != null) out.put(current, buf.toString());
        return out;
    }

    static Schemas parseSchemasOutput(String stdout) {
        Map<String, String> sec = splitSections(stdout);
        return new Schemas(
                parseSchema(sec.get("SA")),
                parseSchema(sec.get("SN")),
                parseSchema(sec.get("SM")),
                parseSchema(sec.get("SM15")),
                parseSchema(sec.get("SN15")),
                parseSchema(sec.get("SA15"))
        );
    }

    /** Parses one framed poll stdout into a TcamSnapshot. */
    static TcamSnapshot parsePollOutput(String stdout, Schemas schemas, long nowMs) {
        Map<String, String> sec = splitSections(stdout);
        TcamSnapshot.Builder b = new TcamSnapshot.Builder(nowMs);

        parseHvBattVoltageEvent(sec.get("V"), b);
        parseHvBattTempEvent(sec.get("T"), b);
        parseHvBattCodeEvent(sec.get("C"), b);

        if (schemas != null) {
            parseAic1s(sec.get("A"), schemas.aic1s, b);
            parseNewEnergy1s(sec.get("N"), schemas.newenergy1s, b);
            parseVmm1s(sec.get("M"), schemas.vmm1s, b);
            parseVmm15s(sec.get("M15"), schemas.vmm15s, b);
            parseNewEnergy15s(sec.get("N15"), schemas.newenergy15s, b);
            parseAic15s(sec.get("A15"), schemas.aic15s, b);
        }

        // Derive HV temp min/avg/max from probe array when hvBattT scalar wasn't present
        if (b.packTempsC != null && b.packTempsC.length > 0 && !Double.isFinite(b.hvTempAvgC)) {
            double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY, sum = 0;
            int cnt = 0;
            for (double c : b.packTempsC) {
                if (!Double.isFinite(c)) continue;
                if (c < min) min = c;
                if (c > max) max = c;
                sum += c;
                cnt++;
            }
            if (cnt > 0) {
                b.hvTempMinC = min;
                b.hvTempMaxC = max;
                b.hvTempAvgC = Math.round((sum / cnt) * 10d) / 10d;
            }
        }
        return b.build();
    }

    /**
     * /tmp/hvbattVoltage_event_up:
     * Lines 0..10: hvBattNr, packNr, hvBattIDc1, hvBattVoltMaxSerlNr, hvBattVoltMinSerlNr,
     *              cellTotNr, battU, cellUMaxNr, cellUMax, cellUMinNr, cellUMin (each "val,valid;")
     * Line 11: tuple count (e.g. "99")
     * Line 12: flat 4-tuples "seq,1,total,1,idx,1,val,1,..." where seq>=3 are cells 1..N in mV.
     */
    static void parseHvBattVoltageEvent(String text, TcamSnapshot.Builder b) {
        if (text == null || text.trim().isEmpty()) return;
        String[] lines = text.trim().split("\\r?\\n");
        if (lines.length >= 11) {
            double iRaw = firstValidInt(lines[2]);
            if (Double.isFinite(iRaw)) {
                double amps = Math.round((iRaw * 0.1d - 1638.0d) * 10d) / 10d;
                if (amps >= -1000 && amps <= 1000) b.packCurrentA = amps;
            }
            double vRaw = firstValidInt(lines[6]);
            if (Double.isFinite(vRaw)) {
                double v = Math.round(vRaw) / 10d;
                if (v >= 100 && v <= 1000) b.packVoltageV = v;
            }
            double maxNo = firstValidInt(lines[7]);
            if (Double.isFinite(maxNo) && maxNo >= 1 && maxNo <= 260) b.cellMaxNo = (int) maxNo;
            double minNo = firstValidInt(lines[9]);
            if (Double.isFinite(minNo) && minNo >= 1 && minNo <= 260) b.cellMinNo = (int) minNo;
        }
        if (lines.length >= 13) {
            int[] cells = parseCellUInfo(lines[12]);
            if (cells != null) b.cellVoltagesMv = cells;
        }
    }

    /**
     * /tmp/hvbattTemp_event_up:
     * Line 2: probe count ("12,1;")
     * Line 5: tuple count ("12")
     * Line 6: flat 6-tuples of (val,valid): probeNo, maxRaw, maxIdx, minRaw, minIdx, probeRaw (offset -40 °C).
     */
    static void parseHvBattTempEvent(String text, TcamSnapshot.Builder b) {
        if (text == null || text.trim().isEmpty()) return;
        String[] lines = text.trim().split("\\r?\\n");
        if (lines.length >= 7) {
            double[] temps = parseCellTInfo(lines[6]);
            if (temps != null) b.packTempsC = temps;
        }
    }

    /** /tmp/hvbattCode_event_up: line 2 holds "<24-char-code>,1;". */
    static void parseHvBattCodeEvent(String text, TcamSnapshot.Builder b) {
        if (text == null || text.trim().isEmpty()) return;
        for (String line : text.trim().split("\\r?\\n")) {
            String clean = line.trim().replace(";", "");
            int comma = clean.indexOf(',');
            String token = comma > 0 ? clean.substring(0, comma).trim() : clean;
            if (token.length() >= 16 && token.length() <= 32 && token.matches("[A-Za-z0-9]+")) {
                b.batteryCode = token;
                return;
            }
        }
    }

    private static void parseAic1s(String text, Map<String, Integer> schema, TcamSnapshot.Builder b) {
        String[] rec = latestRecord(text, schema.size());
        if (rec == null) return;
        double socRaw = validField(rec, schema, "hvBattSoc");
        if (Double.isFinite(socRaw)) {
            double soc = Math.round(socRaw * 0.05d * 100d) / 100d;
            if (soc >= 0 && soc <= 100) b.bmsSocPct = soc;
        }
        if (!Double.isFinite(b.packVoltageV)) {
            double vRaw = validField(rec, schema, "hvBattUDc");
            if (Double.isFinite(vRaw)) {
                double v = vRaw * 0.25d;
                if (v >= 100 && v <= 1000) b.packVoltageV = Math.round(v * 100d) / 100d;
            }
        }
    }

    private static void parseNewEnergy1s(String text, Map<String, Integer> schema, TcamSnapshot.Builder b) {
        String[] rec = latestRecord(text, schema.size());
        if (rec == null) return;
        // hvBattT = "max,1,avg,1,min,1" in 0.1 °C (signed/offsetless tenths verified: 240,223,212 -> 24.0, 22.3, 21.2 °C)
        double[] tTuple = validTuple(rec, schema, "hvBattT");
        if (tTuple != null && tTuple.length >= 3) {
            double tMax = tTuple[0] * 0.1d, tAvg = tTuple[1] * 0.1d, tMin = tTuple[2] * 0.1d;
            if (tMin >= -40 && tMax <= 120 && tMax >= tMin) {
                b.hvTempMaxC = Math.round(tMax * 10d) / 10d;
                b.hvTempAvgC = Math.round(tAvg * 10d) / 10d;
                b.hvTempMinC = Math.round(tMin * 10d) / 10d;
            }
        }
        double conv = validField(rec, schema, "hvConvPwrAct");
        if (Double.isFinite(conv) && conv >= 0 && conv <= 500) b.dcdcPowerW = conv * 20d;
        double aux = validField(rec, schema, "hvAuxActPwr");
        if (Double.isFinite(aux) && aux >= 0 && aux <= 1000) b.hvAuxPowerW = aux * 20d;
        double ac = validField(rec, schema, "acEgyDistbn");
        if (Double.isFinite(ac) && ac >= 0 && ac <= 1022) b.cabinThermW = ac * 20d;
        double thm = validField(rec, schema, "thmEgyDistbn");
        if (Double.isFinite(thm) && thm >= 0 && thm <= 1022) b.battThermW = thm * 20d;
        double dcBus = validField(rec, schema, "uDcDcActHiSide");
        if (Double.isFinite(dcBus)) {
            double v = dcBus * 0.125d;
            if (v >= 100 && v <= 1000) b.dcBusVoltageV = Math.round(v * 10d) / 10d;
        }
        double cpsr = validField(rec, schema, "cPSRU");
        if (Double.isFinite(cpsr)) {
            double v = cpsr * 0.1d;
            if (v >= 6 && v <= 20 && !Double.isFinite(b.lvVoltageV)) b.lvVoltageV = Math.round(v * 10d) / 10d;
        }
        // Fallback cells/temps/pack V/I from newenergy_1s when event files were absent
        if (!Double.isFinite(b.packVoltageV)) {
            double vRaw = validField(rec, schema, "battU");
            if (Double.isFinite(vRaw)) {
                double v = vRaw * 0.1d;
                if (v >= 100 && v <= 1000) b.packVoltageV = Math.round(v * 10d) / 10d;
            }
        }
        if (!Double.isFinite(b.packCurrentA)) {
            double iRaw = validField(rec, schema, "hvBattIDc1");
            if (Double.isFinite(iRaw)) {
                double amps = Math.round((iRaw * 0.1d - 1638.0d) * 10d) / 10d;
                if (amps >= -1000 && amps <= 1000) b.packCurrentA = amps;
            }
        }
        if (b.cellVoltagesMv == null) {
            Integer idx = schema.get("hvBattCellUInfo");
            if (idx != null && idx < rec.length) {
                int[] cells = parseCellUInfo(rec[idx]);
                if (cells != null) b.cellVoltagesMv = cells;
            }
        }
        if (b.packTempsC == null) {
            Integer idx = schema.get("hvBattCellTInfo");
            if (idx != null && idx < rec.length) {
                double[] temps = parseCellTInfo(rec[idx]);
                if (temps != null) b.packTempsC = temps;
            }
        }
    }

    private static void parseVmm1s(String text, Map<String, Integer> schema, TcamSnapshot.Builder b) {
        String[] rec = latestRecord(text, schema.size());
        if (rec == null) return;
        double[] vehU = validTuple(rec, schema, "vehBattU");
        if (vehU != null && vehU.length >= 1) {
            double v = vehU[0] * 0.1d;
            if (v >= 6 && v <= 20) b.lvVoltageV = Math.round(v * 10d) / 10d;
        }
        double socRaw = validField(rec, schema, "battSocRaw");
        if (Double.isFinite(socRaw)) {
            double pct = socRaw * 0.1d;
            if (pct >= 0 && pct <= 100) b.lvSocPct = Math.round(pct * 10d) / 10d;
        }
        double iRaw = validField(rec, schema, "battIRaw");
        if (Double.isFinite(iRaw)) {
            double amps = iRaw / 64.0d - 512.0d;
            if (amps >= -512 && amps <= 512) b.lvCurrentA = Math.round(amps * 100d) / 100d;
        }
        double tRaw = validField(rec, schema, "battTRaw");
        if (Double.isFinite(tRaw)) {
            double c = tRaw * 0.5d - 128.0d;
            if (c >= -50 && c <= 120) b.lvTempC = Math.round(c * 10d) / 10d;
        }
        double rRaw = validField(rec, schema, "battRRaw");
        if (Double.isFinite(rRaw)) {
            double mohm = rRaw * 0.1d;
            if (mohm > 0 && mohm <= 200) b.lvResistanceMohm = Math.round(mohm * 10d) / 10d;
        }
        double odo = validField(rec, schema, "bkpOfDstTrvld");
        if (Double.isFinite(odo) && odo > 0 && odo < 2_000_000 && !Double.isFinite(b.odometerKm)) {
            b.odometerKm = odo;
        }
    }

    private static void parseVmm15s(String text, Map<String, Integer> schema, TcamSnapshot.Builder b) {
        String[] rec = latestRecord(text, schema.size());
        if (rec == null) return;
        double days = validField(rec, schema, "battTiInSrvRaw");
        if (Double.isFinite(days) && days >= 0 && days <= 20_000) b.lvServiceDays = (int) Math.round(days);
        double cap = validField(rec, schema, "battCpEstimdRaw");
        if (Double.isFinite(cap) && cap >= 1 && cap <= 200) b.lvCapacityAh = cap;
        double rel = validField(rec, schema, "battCpRel");
        if (Double.isFinite(rel)) {
            double cn = rel * 0.01d;
            if (cn >= 0 && cn <= 2.5) b.lvRelCapacityCn = Math.round(cn * 100d) / 100d;
        }
        double tot = validField(rec, schema, "totDstTrvld");
        if (Double.isFinite(tot) && tot > 0 && tot < 20_000_000) {
            b.odometerKm = Math.round(tot) / 10d;
        }
    }

    private static void parseNewEnergy15s(String text, Map<String, Integer> schema, TcamSnapshot.Builder b) {
        String[] rec = latestRecord(text, schema.size());
        if (rec == null) return;
        double dcha = validField(rec, schema, "hvBattEgyAvlDcha1");
        if (Double.isFinite(dcha) && dcha >= 0 && dcha <= 8190) b.energyLeftWh = dcha * 20d;
        double chrg = validField(rec, schema, "hvBattEgyAvlChrg1");
        if (Double.isFinite(chrg) && chrg >= 0 && chrg <= 8190) b.energyRoomWh = chrg * 20d;
        double cap = validField(rec, schema, "hvBattCap");
        if (Double.isFinite(cap)) {
            double ah = cap * 0.1d;
            if (ah >= 10 && ah <= 500) b.hvBattCapAh = Math.round(ah * 10d) / 10d;
        }
        double totChrgCap = validField(rec, schema, "totChrgCap");
        if (Double.isFinite(totChrgCap) && totChrgCap >= 100 && totChrgCap <= 2_000_000_000d) {
            b.totChrgCapAh = Math.round(totChrgCap) / 100d;
        }
        double totDchaCap = validField(rec, schema, "totDchaCap");
        if (Double.isFinite(totDchaCap) && totDchaCap >= 100 && totDchaCap <= 2_000_000_000d) {
            b.totDchaCapAh = Math.round(totDchaCap) / 100d;
        }
        double totChrgEgy = validField(rec, schema, "totChrgEgy");
        if (Double.isFinite(totChrgEgy) && totChrgEgy >= 1 && totChrgEgy <= 1_000_000_000d) {
            b.totChrgEgyWh = totChrgEgy;
        }
        double totDchaEgy = validField(rec, schema, "totDchaEgy");
        if (Double.isFinite(totDchaEgy) && totDchaEgy >= 1 && totDchaEgy <= 1_000_000_000d) {
            b.totDchaEgyWh = totDchaEgy;
        }
        double iso = validField(rec, schema, "hvIsoR");
        if (Double.isFinite(iso) && iso > 0 && iso <= 100_000) b.hvIsoRKohm = iso;
        double bal = validField(rec, schema, "hvBattBalFlg");
        if (Double.isFinite(bal) && bal >= 0 && bal <= 10) b.hvBattBalFlg = (int) Math.round(bal);
        double lo = validField(rec, schema, "hvBattSocLimMin");
        if (Double.isFinite(lo)) {
            double pct = lo * 0.05d;
            if (pct >= 0 && pct <= 30) b.socLimMinPct = Math.round(pct * 100d) / 100d;
        }
        double hi = validField(rec, schema, "hvBattSocLimMax");
        if (Double.isFinite(hi)) {
            double pct = hi * 0.05d;
            if (pct >= 70 && pct <= 100) b.socLimMaxPct = Math.round(pct * 100d) / 100d;
        }
    }

    private static void parseAic15s(String text, Map<String, Integer> schema, TcamSnapshot.Builder b) {
        String[] rec = latestRecord(text, schema.size());
        if (rec == null) return;
        double egyCdn = validField(rec, schema, "hvBattEgyCdn");
        if (Double.isFinite(egyCdn)) {
            double pct = egyCdn * 0.5d;
            if (pct > 0 && pct <= 100) b.sohPct = pct;
        }
        double pwrCdn = validField(rec, schema, "hvBattPwrCdn");
        if (Double.isFinite(pwrCdn)) {
            double pct = pwrCdn * 0.5d;
            if (pct > 0 && pct <= 100) b.sohPowerPct = pct;
        }
        double coolIn = validField(rec, schema, "hvBattCooltT");
        if (Double.isFinite(coolIn)) {
            double c = Math.round((coolIn * 0.1d - 60.0d) * 10d) / 10d;
            if (c >= -45 && c <= 125) b.hvCoolantInC = c;
        }
        double coolOut = validField(rec, schema, "hvBattCooltOutletT");
        if (Double.isFinite(coolOut)) {
            double c = Math.round((coolOut * 0.1d - 60.0d) * 10d) / 10d;
            if (c >= -45 && c <= 125) b.hvCoolantOutC = c;
        }
    }

    /**
     * Extracts the last complete bigdata record from a rolling 1s/15s file (even when truncated at the start by tail -c).
     * Each record is: "<unixTs>;field0;field1;...;field(N-1);<crc>;"
     */
    static String[] latestRecord(String text, int fieldCount) {
        if (text == null || fieldCount <= 0) return null;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return null;
        String[] tokens = trimmed.split(";");
        // Walk backwards looking for a 10-digit unix timestamp followed by fieldCount fields and a numeric CRC.
        for (int i = tokens.length - fieldCount - 2; i >= 0; i--) {
            if (isUnixTimestamp(tokens[i]) && isIntegerToken(tokens[i + fieldCount + 1])) {
                String[] out = new String[fieldCount];
                System.arraycopy(tokens, i + 1, out, 0, fieldCount);
                return out;
            }
        }
        // Handle trailing record without trailing semicolon if CRC token is at tokens.length - 1
        int start = tokens.length - fieldCount - 2;
        if (start >= 0 && isUnixTimestamp(tokens[start])) {
            String[] out = new String[fieldCount];
            System.arraycopy(tokens, start + 1, out, 0, fieldCount);
            return out;
        }
        return null;
    }

    /**
     * Parses hvBattCellUInfo flat CSV of 4-tuples: (seq, valid, total, valid, idx, valid, val, valid).
     * Entries with seq >= 3 carry (cellIndex 1..N, millivolts 2000..5000).
     */
    static int[] parseCellUInfo(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String clean = raw.trim().replace(";", "");
        String[] parts = clean.split(",");
        if (parts.length < 32) return null;
        Map<Integer, Integer> byCell = new HashMap<>();
        int maxCell = 0;
        for (int i = 0; i + 7 < parts.length; i += 8) {
            int seq = parseInt(parts[i], -1);
            int seqV = parseInt(parts[i + 1], 0);
            int idx = parseInt(parts[i + 4], -1);
            int idxV = parseInt(parts[i + 5], 0);
            int mv = parseInt(parts[i + 6], -1);
            int mvV = parseInt(parts[i + 7], 0);
            if (seq >= 3 && seqV == 1 && idxV == 1 && mvV == 1 && idx >= 1 && idx <= 260 && mv >= 2000 && mv <= 5000) {
                byCell.put(idx, mv);
                if (idx > maxCell) maxCell = idx;
            }
        }
        if (maxCell < 10 || byCell.size() < 10) return null;
        int[] out = new int[maxCell];
        for (int c = 1; c <= maxCell; c++) {
            Integer mv = byCell.get(c);
            if (mv == null) return null;
            out[c - 1] = mv;
        }
        return out;
    }

    /**
     * Parses hvBattCellTInfo flat CSV of 6-tuples (12 tokens per probe):
     * (probeNo,1, maxRaw,1, maxIdx,1, minRaw,1, minIdx,1, probeRaw,1), where tempC = probeRaw - 40.
     */
    static double[] parseCellTInfo(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String clean = raw.trim().replace(";", "");
        String[] parts = clean.split(",");
        if (parts.length < 24) return null;
        Map<Integer, Double> byProbe = new HashMap<>();
        int maxProbe = 0;
        for (int i = 0; i + 11 < parts.length; i += 12) {
            int probe = parseInt(parts[i], -1);
            int pV = parseInt(parts[i + 1], 0);
            int tRaw = parseInt(parts[i + 10], -1);
            int tV = parseInt(parts[i + 11], 0);
            if (pV == 1 && tV == 1 && probe >= 1 && probe <= 48 && tRaw >= 0 && tRaw <= 250) {
                double c = tRaw - 40.0d;
                if (c >= -40 && c <= 120) {
                    byProbe.put(probe, c);
                    if (probe > maxProbe) maxProbe = probe;
                }
            }
        }
        if (maxProbe < 2 || byProbe.size() < 2) return null;
        double[] out = new double[maxProbe];
        for (int p = 1; p <= maxProbe; p++) {
            Double c = byProbe.get(p);
            out[p - 1] = c == null ? Double.NaN : c;
        }
        return out;
    }

    private static double validField(String[] rec, Map<String, Integer> schema, String key) {
        Integer idx = schema.get(key);
        if (idx == null || idx < 0 || idx >= rec.length) return Double.NaN;
        return firstValidInt(rec[idx]);
    }

    private static double[] validTuple(String[] rec, Map<String, Integer> schema, String key) {
        Integer idx = schema.get(key);
        if (idx == null || idx < 0 || idx >= rec.length) return null;
        String token = rec[idx].trim().replace(";", "");
        String[] parts = token.split(",");
        if (parts.length < 2 || (parts.length & 1) != 0) return null;
        List<Double> vals = new ArrayList<>(parts.length / 2);
        for (int i = 0; i + 1 < parts.length; i += 2) {
            int valid = parseInt(parts[i + 1], 0);
            double val = parseDouble(parts[i]);
            if (valid != 1 || !Double.isFinite(val)) return null;
            vals.add(val);
        }
        double[] out = new double[vals.size()];
        for (int i = 0; i < vals.size(); i++) out[i] = vals.get(i);
        return out;
    }

    private static double firstValidInt(String token) {
        if (token == null) return Double.NaN;
        String clean = token.trim().replace(";", "");
        String[] parts = clean.split(",");
        if (parts.length < 2) return Double.NaN;
        if (parseInt(parts[1], 0) != 1) return Double.NaN;
        return parseDouble(parts[0]);
    }

    private static boolean isUnixTimestamp(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() != 10) return false;
        for (int i = 0; i < 10; i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        long v = Long.parseLong(t);
        return v >= 1_500_000_000L && v <= 2_500_000_000L;
    }

    private static boolean isIntegerToken(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty() || t.length() > 10) return false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static int parseInt(String s, int fallback) {
        if (s == null) return fallback;
        try { return Integer.parseInt(s.trim()); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static double parseDouble(String s) {
        if (s == null) return Double.NaN;
        try { return Double.parseDouble(s.trim()); }
        catch (NumberFormatException ignored) { return Double.NaN; }
    }
}
