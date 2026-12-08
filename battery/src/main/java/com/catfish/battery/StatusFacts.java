package com.catfish.battery;

import java.util.Map;

import org.json.JSONObject;

/**
 * The Status page facts rows and Pack header counters for one poll, from BatteryDataHub.dataJson(), with the WebView
 * drawCells/drawTemps rules, and the capacity strip: nominal, usable and remaining energy. Missing values are "--".
 */
final class StatusFacts {
    final String cellMax, cellMin, cellDelta;
    final int deltaLevel, tempMaxLevel, tempMinLevel;
    final String tempMax, tempMin, tempSpread;
    /** Under each extreme: which cell / sensor it is ("BMS" for the BMS's own max / min); under each spread: how many it covers. */
    final String cellMaxNote, cellMinNote, cellDeltaNote, tempMaxNote, tempMinNote, tempSpreadNote;
    /** Optional DoIP first-class summary columns (empty when no DoIP data so non-DoIP layouts stay unchanged). */
    final String cellSocDiff, cellSocDiffNote, tempEnvTitle, tempEnv, tempEnvNote;
    final int cellSocDiffLevel;
    /**
     * Capacity strip (2026-12-01, replaces the used / charged / regen / cost totals, which the Charging and Data pages
     * keep): nominal = cells x Ah x 3.2 V; usable = the BMS's window today (energy left + room to full, CAN 0x286 +
     * 0x298); remaining = the BMS's energy left (else window x SOC, "≈"). Shares are of the nominal, for the bar.
     */
    final String nominal, nominalNote, usable, usableNote, remaining, remainingNote;
    final double remainingShare, usedShare, lossShare;
    final String cellCount, sensorCount;
    final String legendVmin, legendVmax, legendTmin, legendTmax;
    /** True when per-cell voltages are split into LFP + NCM (AB mixed-chemistry) groups. */
    final boolean mixedCells;
    /** True when the car exposes live hybrid/trip/chassis telemetry instead of per-cell / pack-sensor arrays. */
    final boolean hybridSummary;
    final String hyBadgeTop, hyBadgeBottom, hyLegendLeft, hyLegendMid;
    final String[] hyTitle = new String[6], hyVal = new String[6], hyNote = new String[6];

    private StatusFacts(Integer vMax, Integer vMin, Integer vMaxNo, Integer vMinNo, Double tMax, Double tMin, Integer tMaxNo,
                        Integer tMinNo, boolean fractionalTemps, int cells, int sensors, int cellTotal, int sensorTotal,
                        CellChemistry chem, JSONObject data) {
        boolean mixed = chem != null && chem.mixed && cells > 0;
        boolean mixedScalarFallback = !mixed && cells == 0 && VehicleProfile.isMixedPack() && vMax != null && vMin != null;
        mixedCells = mixed;
        Integer rawDelta = vMax != null && vMin != null && vMax >= vMin ? vMax - vMin : null;
        Integer delta = mixed ? chem.effectiveSpreadMv() : rawDelta;
        cellMax = StatusFormat.whole(vMax, " mV");
        cellMin = StatusFormat.whole(vMin, " mV");
        cellDelta = StatusFormat.whole(delta, " mV");
        deltaLevel = mixedScalarFallback ? StatusFormat.GOOD : StatusFormat.deltaLevel(delta);
        Double spread = tMax == null || tMin == null ? null : tMax - tMin;
        tempMax = tMax == null ? UiFormat.MISSING : fractionalTemps ? UiFormat.fixed(tMax, 1, " \u00b0C") : StatusFormat.whole((int) Math.round(tMax), " \u00b0C");
        tempMaxLevel = StatusFormat.tempLevel(tMax == null ? null : (int) Math.round(tMax));
        tempMinLevel = StatusFormat.tempLevel(tMin == null ? null : (int) Math.round(tMin));
        tempMin = tMin == null ? UiFormat.MISSING : fractionalTemps ? UiFormat.fixed(tMin, 1, " \u00b0C") : StatusFormat.whole((int) Math.round(tMin), " \u00b0C");
        tempSpread = spread == null ? UiFormat.MISSING : fractionalTemps ? UiFormat.fixed(spread, 1, " \u00b0C") : StatusFormat.whole((int) Math.round(spread), " \u00b0C");
        JSONObject doip = data.optJSONObject("doip"), sources = data.optJSONObject("telemetrySources");
        String bms = vMax == null ? UiFormat.MISSING : "BMS";
        if (mixed) {
            cellMaxNote = vMaxNo != null ? I18n.t(chem.isNmc(vMaxNo) ? "NCM" : "LFP") + " \u00b7 " + I18n.f("Cell %d", vMaxNo) : bms;
            cellMinNote = vMinNo != null ? I18n.t(chem.isNmc(vMinNo) ? "NCM" : "LFP") + " \u00b7 " + I18n.f("Cell %d", vMinNo) : bms;
            Integer lSp = chem.lfp.spreadOrNull(), nSp = chem.nmc.spreadOrNull();
            if (lSp != null && nSp != null) {
                cellDeltaNote = I18n.t("LFP") + " " + lSp + " \u00b7 " + I18n.t("NCM") + " " + nSp;
            } else if (lSp != null) {
                cellDeltaNote = I18n.t("LFP") + " \u00b7 " + I18n.f("%d cells", chem.lfp.count);
            } else if (nSp != null) {
                cellDeltaNote = I18n.t("NCM") + " \u00b7 " + I18n.f("%d cells", chem.nmc.count);
            } else {
                cellDeltaNote = cells > 0 ? I18n.f(cells == 1 ? "%d cell" : "%d cells", cells) : bms;
            }
        } else {
            cellMaxNote = vMaxNo != null ? I18n.f("Cell %d", vMaxNo) : bms;
            cellMinNote = vMinNo != null ? I18n.f("Cell %d", vMinNo) : bms;
            cellDeltaNote = mixedScalarFallback ? I18n.t("Raw · BMS")
                    : cells > 0 ? I18n.f(cells == 1 ? "%d cell" : "%d cells", cells) : bms;
        }
        Double socMax = num(doip, "cellSocMaxPct"), socMin = num(doip, "cellSocMinPct");
        if (socMax != null && socMin != null && socMax >= socMin) {
            double socDiff = socMax - socMin;
            cellSocDiff = UiFormat.fixed(socDiff, 2, " %");
            cellSocDiffNote = UiFormat.fixed(socMin, 1, "") + "\u2013" + UiFormat.fixed(socMax, 1, " %");
            cellSocDiffLevel = socDiff <= 2.0 ? StatusFormat.GOOD : socDiff <= 5.0 ? StatusFormat.WARN : StatusFormat.DANGER;
        } else {
            cellSocDiff = "";
            cellSocDiffNote = "";
            cellSocDiffLevel = StatusFormat.GOOD;
        }
        tempMaxNote = tMaxNo != null ? I18n.f("Sensor %d", tMaxNo) : UiFormat.MISSING;
        tempMinNote = tMinNo != null ? I18n.f("Sensor %d", tMinNo) : UiFormat.MISSING;
        tempSpreadNote = sensors > 0 ? I18n.f(sensors == 1 ? "%d sensor" : "%d sensors", sensors) : UiFormat.MISSING;
        Double doipCool = num(doip, "hvCoolantTempHiResC"), doipAmb = num(doip, "ambientTempC");
        JSONObject tcamObj = data.optJSONObject("tcam");
        Double tcamCool = num(tcamObj, "hvCoolantInC");
        JSONObject hyForAmb = data.optJSONObject("hybrid");
        Double hyAmb = hyForAmb == null ? null : num(hyForAmb, "ambientTempC");
        if (doipAmb != null) {
            tempEnvTitle = I18n.t("Ambient");
            tempEnv = UiFormat.fixed(doipAmb, 1, " \u00b0C");
            tempEnvNote = doipCool != null ? I18n.f("Coolant %.1f °C", doipCool) : I18n.t("BCM sensor");
        } else if (doipCool != null) {
            tempEnvTitle = I18n.t("Coolant");
            tempEnv = UiFormat.fixed(doipCool, 1, " \u00b0C");
            tempEnvNote = I18n.t("HV loop");
        } else if (hyAmb != null && (cells > 0 || sensors > 0)) {
            tempEnvTitle = I18n.t("Ambient");
            tempEnv = UiFormat.fixed(hyAmb, 0, " \u00b0C");
            Double hyCab = num(hyForAmb, "cabinTempC");
            tempEnvNote = tcamCool != null ? I18n.f("Coolant %.1f °C", tcamCool)
                    : hyCab != null ? I18n.t("Cabin") + " " + UiFormat.fixed(hyCab, 0, " \u00b0C") : I18n.t("Vehicle sensor");
        } else if (tcamCool != null) {
            tempEnvTitle = I18n.t("Coolant");
            tempEnv = UiFormat.fixed(tcamCool, 1, " \u00b0C");
            tempEnvNote = I18n.t("HV loop");
        } else {
            tempEnvTitle = "";
            tempEnv = "";
            tempEnvNote = "";
        }
        legendVmin = cellMin;
        legendVmax = cellMax;
        legendTmin = tempMin;
        legendTmax = tempMax;
        cellCount = (cellTotal > 0 ? cells + "/" + cellTotal : UiFormat.MISSING) + " " + I18n.t("cells");
        sensorCount = (sensorTotal > 0 ? sensors + "/" + sensorTotal : UiFormat.MISSING) + " " + I18n.t("sensors");

        JSONObject v = data.optJSONObject("vehicle"), bmsData = data.optJSONObject("bms"), soh = data.optJSONObject("soh");
        Double kwh = num(v, "kwh"), ah = num(v, "ah"), seen = num(v, "seenCells");
        double nominalWh = kwh == null ? Double.NaN : kwh * 1000;
        Double left = num(bmsData, "leftWh"), room = num(bmsData, "roomWh");
        double usableWh = left != null && room != null ? left + room : num(v, "usableWh") == null ? Double.NaN : num(v, "usableWh");
        // no BMS energy on this car: the energy per SOC point measured on drives x 100, an estimate
        Double perSoc = num(v, "measuredWhPerSoc");
        boolean usableMeasured = !Double.isFinite(usableWh) && VehicleProfile.bmsDetailNotReported() && perSoc != null;
        if (usableMeasured) usableWh = perSoc * 100;
        Double reported = num(data, "energyWh"), estimate = num(data, "energyEstWh");
        double remainingWh = reported != null ? reported : estimate != null ? estimate : Double.NaN;
        boolean estimated = reported == null && estimate != null;
        boolean becmSoh = soh != null && SohRecorder.BECM.equals(soh.optString("source")) && num(soh, "pct") != null;
        Double sohPct = becmSoh ? num(soh, "pct") : (num(bmsData, "sohPct") != null ? num(bmsData, "sohPct") : num(soh, "pct"));
        Double reportedKwh = num(v, "reportedKwh");
        if (!Double.isFinite(nominalWh) && reportedKwh != null) nominalWh = reportedKwh * 1000;
        nominal = kwhText(reportedKwh != null ? reportedKwh * 1000 : nominalWh, "");
        nominalNote = seen != null && seen > 0 && ah != null ? I18n.f("%d cells × %.1f Ah", (int) Math.round(seen), ah)
                : ah != null ? UiFormat.fixed(ah, 1, " Ah") : UiFormat.MISSING;
        usable = kwhText(usableWh, usableMeasured ? "≈ " : "");
        String ofDenomFmt = VehicleProfile.reportsPackCapacity() ? "%.0f %% of reported" : "%.0f %% of nominal";
        String ofNominal = Double.isFinite(nominalWh) && Double.isFinite(usableWh) ? I18n.f(ofDenomFmt, 100 * usableWh / nominalWh) : "";
        String sohText = sohPct != null ? "SOH " + UiFormat.fixed(sohPct, becmSoh ? 2 : 1, " %") : "";
        usableNote = join(ofNominal, usableMeasured ? I18n.t("measured on drives") : sohText);
        boolean doipEnergy = sources != null && "DoIP BECM 4A23".equals(sources.optString("energyWh")) && !estimated;
        remaining = doipEnergy && Double.isFinite(remainingWh) ? UiFormat.fixed(remainingWh / 1000, 2, " kWh") : kwhText(remainingWh, "");
        String ofUsable = Double.isFinite(usableWh) && Double.isFinite(remainingWh) ? I18n.f("%.0f %% of usable", 100 * remainingWh / usableWh) : "";
        remainingNote = join(ofUsable, estimated ? I18n.t("estimate") : "");
        double scale = Double.isFinite(nominalWh) ? nominalWh : usableWh;
        remainingShare = share(remainingWh, scale);
        usedShare = Double.isFinite(usableWh) && Double.isFinite(remainingWh) ? share(Math.max(0, usableWh - remainingWh), scale) : Double.NaN;
        lossShare = Double.isFinite(nominalWh) && Double.isFinite(usableWh) ? share(Math.max(0, nominalWh - usableWh), scale) : Double.NaN;

        JSONObject hy = data.optBoolean("streamConnected", false) ? data.optJSONObject("hybrid") : null;
        boolean noCellBus = cells == 0 && sensors == 0 && vMax == null && tMax == null;
        boolean hasHy = noCellBus && hy != null && hy.length() > 0;
        hybridSummary = hasHy;
        if (hasHy) {
            Double comb = num(hy, "combinedRangeKm"), fuelKm = num(hy, "fuelRangeKm"), evKmNow = num(data, "rangeKm");
            Double fuelPct = num(hy, "fuelPct"), elc = num(hy, "tripAvgElc"), fuelUse = num(hy, "tripAvgFuel");
            Double cabin = num(hy, "cabinTempC"), amb = num(hy, "ambientTempC");
            Double pFl = num(hy, "tirePressureFl"), pFr = num(hy, "tirePressureFr"), pRl = num(hy, "tirePressureRl"), pRr = num(hy, "tirePressureRr");
            Double svcKm = num(hy, "maintenanceKm"), svcDays = num(hy, "maintenanceDays");
            Double dm = num(hy, "driveMode"), apvpBm = num(hy, "apvpBatteryUsageMode"), vhalBm = num(hy, "hybridBatteryMode");
            Double regen = num(hy, "regenLevel"), rpm = num(hy, "engineRpm");
            Double engKm = num(hy, "engineMileageKm"), fuelSaved = num(hy, "fuelSavedL");
            Double dDrv = num(hy, "energyDrivingPct"), dCli = num(hy, "energyClimatePct"), dBat = num(hy, "energyBatteryPct"), dOth = num(hy, "energyOtherPct");
            Double warn = num(hy, "batteryWarning"), runaway = num(hy, "thermalRunaway");
            JSONObject sigs = data.optJSONObject("signals");
            JSONObject odoObj = sigs == null ? null : sigs.optJSONObject("ODOMETER");
            Double odoKm = num(odoObj, "v");

            String dmStr = dm != null ? I18n.t(Lynk08Vhal.driveModeLabel(dm)) : "";
            String bmStr = apvpBm != null && apvpBm > 0 ? I18n.t(Lynk08Vhal.apvpBatteryUsageLabel(apvpBm))
                    : vhalBm != null ? I18n.t(Lynk08Vhal.hybridBatteryModeLabel(vhalBm)) : "";
            hyBadgeTop = !dmStr.isEmpty() && !bmStr.isEmpty() ? dmStr + " \u00b7 " + bmStr
                    : !dmStr.isEmpty() ? dmStr : !bmStr.isEmpty() ? bmStr : cellCount;
            hyBadgeBottom = elc != null ? I18n.f("%.1f kWh/100km", elc)
                    : fuelPct != null ? I18n.t("Fuel") + " " + UiFormat.fixed(fuelPct, 0, " %") : sensorCount;

            boolean isHybrid = VehicleProfile.hasCombustionEngine()
                    || comb != null || fuelKm != null || fuelPct != null
                    || vhalBm != null || engKm != null || fuelSaved != null;
            String regPart = regen != null ? I18n.t("Regen") + " " + I18n.t(Lynk08Vhal.regenLevelLabel(regen)) : "";

            StringBuilder split = new StringBuilder();
            if (dDrv != null) split.append(I18n.t("Drive")).append(' ').append(UiFormat.fixed(dDrv, 0, "%"));
            if (dCli != null) { if (split.length() > 0) split.append(" \u00b7 "); split.append(I18n.t("Climate")).append(' ').append(UiFormat.fixed(dCli, 0, "%")); }
            if (dBat != null) { if (split.length() > 0) split.append(" \u00b7 "); split.append(I18n.t("Thermal")).append(' ').append(UiFormat.fixed(dBat, 0, "%")); }
            if (dOth != null) { if (split.length() > 0) split.append(" \u00b7 "); split.append(I18n.t("Other")).append(' ').append(UiFormat.fixed(dOth, 0, "%")); }
            hyLegendMid = split.length() > 0 ? I18n.t("Energy split") + "  " + split : I18n.t("Vehicle telemetry");

            if (isHybrid) {
                String evShareStr = "";
                if (odoKm != null && engKm != null && odoKm >= engKm && odoKm > 0) {
                    evShareStr = I18n.f("EV share %.1f %%", (odoKm - engKm) / odoKm * 100);
                }
                // the DX11 keeps its fuel-saving estimate at 0.0 L whatever was driven: a zero is "not given", not shown
                String savedStr = fuelSaved != null && fuelSaved > 0 ? I18n.f("Saved %.1f L", fuelSaved) : "";
                String leftDetail = join(evShareStr, savedStr);
                hyLegendLeft = I18n.t("Hybrid") + (UiFormat.MISSING.equals(leftDetail) ? "" : "  " + leftDetail);

                hyTitle[0] = I18n.t("Combined range");
                hyVal[0] = comb != null ? UiFormat.fixed(comb, 0, " km") : UiFormat.MISSING;
                String evPart = evKmNow != null ? I18n.t("EV") + " " + UiFormat.fixed(evKmNow, 0, "") : "";
                String fuPart = fuelKm != null ? I18n.t("Fuel") + " " + UiFormat.fixed(fuelKm, 0, "") : "";
                hyNote[0] = join(evPart, fuPart);

                hyTitle[1] = I18n.t("Fuel level");
                hyVal[1] = fuelPct != null ? UiFormat.fixed(fuelPct, 0, " %") : UiFormat.MISSING;
                String rpmPart = rpm != null && rpm > 0 ? UiFormat.fixed(rpm, 0, " rpm") : ""; // only while the engine runs
                hyNote[1] = join(regPart, rpmPart);

                hyTitle[2] = I18n.t("Car avg use");
                hyVal[2] = elc != null ? UiFormat.fixed(elc, 1, "") : UiFormat.MISSING;
                hyNote[2] = elc != null ? (fuelUse != null ? "kWh/100km \u00b7 " + UiFormat.fixed(fuelUse, 1, " L") : "kWh/100km") : UiFormat.MISSING;
            } else {
                JSONObject flowObj = data.optJSONObject("flow");
                Double ratedRem = num(flowObj, "ratedRemainKm");
                if (ratedRem == null && sigs != null) ratedRem = num(sigs.optJSONObject("RANGE_RATED"), "v");
                Double fullRem = num(flowObj, "fullRangeKm");
                if (fullRem == null && sigs != null) fullRem = num(sigs.optJSONObject("FULL_RANGE"), "v");
                Double targetSoc = num(flowObj, "targetSoc");
                Double tripKm = num(hy, "tripDistanceKm");

                String evLeftDetail = join(dmStr, regPart);
                hyLegendLeft = I18n.t("Drive & chassis") + (UiFormat.MISSING.equals(evLeftDetail) ? "" : "  " + evLeftDetail);

                hyTitle[0] = I18n.t("Rated-condition range");
                hyVal[0] = ratedRem != null ? UiFormat.fixed(ratedRem, 0, " km")
                        : evKmNow != null ? UiFormat.fixed(evKmNow, 0, " km") : UiFormat.MISSING;
                if (fullRem != null && fullRem > 0) {
                    hyNote[0] = targetSoc != null
                            ? I18n.f("Target %d %% · %d km", (int) Math.round(targetSoc), (int) Math.round(fullRem))
                            : I18n.f("Full %d km", (int) Math.round(fullRem));
                } else {
                    hyNote[0] = evKmNow != null && ratedRem != null
                            ? I18n.t("Dynamic") + " " + UiFormat.fixed(evKmNow, 0, " km") : UiFormat.MISSING;
                }

                hyTitle[1] = I18n.t("Drive mode");
                hyVal[1] = !dmStr.isEmpty() ? dmStr : UiFormat.MISSING;
                hyNote[1] = !regPart.isEmpty() ? regPart : UiFormat.MISSING;

                hyTitle[2] = I18n.t("Car avg use");
                hyVal[2] = elc != null ? UiFormat.fixed(elc, 1, "") : UiFormat.MISSING;
                hyNote[2] = elc != null
                        ? (tripKm != null && tripKm > 0 ? "kWh/100km \u00b7 " + UiFormat.fixed(tripKm, 0, " km") : "kWh/100km")
                        : UiFormat.MISSING;
            }

            hyTitle[3] = I18n.t("Cabin / Ambient");
            hyVal[3] = cabin != null || amb != null
                    ? (cabin != null ? UiFormat.fixed(cabin, 0, "\u00b0") : UiFormat.MISSING) + " / "
                    + (amb != null ? UiFormat.fixed(amb, 0, "\u00b0") : UiFormat.MISSING)
                    : UiFormat.MISSING;
            String safeText = (runaway != null && Math.rint(runaway) != 0) ? I18n.t("Alert")
                    : (warn != null && Math.rint(warn) != 1) ? I18n.t(Lynk08Vhal.batteryWarningLabel(warn))
                    : (runaway != null || warn != null) ? I18n.t("Normal") : "";
            hyNote[3] = safeText.isEmpty() ? UiFormat.MISSING : I18n.t("Battery") + " " + safeText;

            hyTitle[4] = I18n.t("Tire pressure");
            hyVal[4] = pFl != null && pFr != null ? UiFormat.fixed(pFl, 1, "") + " / " + UiFormat.fixed(pFr, 1, "") : UiFormat.MISSING;
            hyNote[4] = pRl != null && pRr != null ? I18n.t("Rear") + " " + UiFormat.fixed(pRl, 1, "") + " / " + UiFormat.fixed(pRr, 1, " bar") : UiFormat.MISSING;

            hyTitle[5] = I18n.t("Next service");
            hyVal[5] = svcKm != null ? UiFormat.fixed(svcKm, 0, " km") : UiFormat.MISSING;
            hyNote[5] = svcDays != null ? I18n.f("%d days left", (int) Math.round(svcDays)) : UiFormat.MISSING;
        } else {
            hyBadgeTop = hyBadgeBottom = hyLegendLeft = hyLegendMid = "";
        }
    }

    private static String kwhText(double wh, String prefix) {
        return Double.isFinite(wh) ? prefix + UiFormat.fixed(wh / 1000, 1, " kWh") : UiFormat.MISSING;
    }

    private static double share(double wh, double of) {
        return Double.isFinite(wh) && Double.isFinite(of) && of > 0 ? Math.max(0, Math.min(1, wh / of)) : Double.NaN;
    }

    private static String join(String a, String b) {
        if (a.isEmpty()) return b.isEmpty() ? UiFormat.MISSING : b;
        return b.isEmpty() ? a : a + " \u00b7 " + b;
    }

    static StatusFacts from(JSONObject data) {
        boolean live = data.optBoolean("streamConnected", false);
        Map<Integer, Integer> cells = CellsModel.cellSamples(data);
        Integer max = null, min = null, maxNo = null, minNo = null;
        for (Map.Entry<Integer, Integer> e : new java.util.TreeMap<>(cells).entrySet()) {
            int v = e.getValue();
            if (max == null || v > max) { max = v; maxNo = e.getKey(); }
            if (min == null || v < min) { min = v; minNo = e.getKey(); }
        }
        if (max == null) {
            Double bmsMax = live ? range(data, "cellMaxV", 2, 5) : null, bmsMin = live ? range(data, "cellMinV", 2, 5) : null;
            max = bmsMax == null ? null : (int) Math.round(bmsMax * 1000);
            min = bmsMin == null ? null : (int) Math.round(bmsMin * 1000);
        }
        Map<Integer, Double> temps = CellsModel.sensorTempsExact(data);
        Double tMax = null, tMin = null;
        Integer tMaxNo = null, tMinNo = null;
        boolean fractionalTemps = false;
        for (Map.Entry<Integer, Double> e : new java.util.TreeMap<>(temps).entrySet()) {
            double v = e.getValue();
            if (Math.abs(v - Math.rint(v)) > 0.005) fractionalTemps = true;
            if (tMax == null || v > tMax) { tMax = v; tMaxNo = e.getKey(); }
            if (tMin == null || v < tMin) { tMin = v; tMinNo = e.getKey(); }
        }
        int cellTotal = SchematicData.cellCount(data);
        CellChemistry chem = CellChemistry.analyze(cells, cellTotal, VehicleProfile.mixedNmcMask(cellTotal));
        int sensorTotal = CellsModel.sensorCount(data);
        return new StatusFacts(max, min, maxNo, minNo, tMax, tMin, tMaxNo, tMinNo, fractionalTemps, cells.size(), temps.size(),
                cellTotal, sensorTotal, chem, data);
    }

    private static Double num(JSONObject o, String key) {
        Object v = o == null ? null : o.opt(key);
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
    }

    private static Double range(JSONObject o, String key, double lo, double hi) {
        Double d = num(o, key);
        return d == null || d < lo || d > hi ? null : d;
    }
}
