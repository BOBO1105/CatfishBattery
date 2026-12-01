package com.catfish.battery;

import android.content.Context;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only view of the vehicle-property stream cache already used by Custom Profiles. */
public final class VehicleBatteryReader {
    private static final String TAG = "CFBatteryReader";
    private static final int SOC_PERCENT = 0x2160730E;
    private static final int SOC_DISPLAY = 0x21608057;
    static final int SOC_APVP = 0x126005BA;
    /**
     * SOC preference. HvBattSoc (APVP, the BMS value in 0.05 % steps) first: on build 244520 both VHAL percentages are
     * whole numbers (2026-11-21: TYPE_EV_BATTERY_PERCENTAGE 80.0, DispHvBattLvlOfChrg 80.0, HvBattSoc 80.95), so the
     * page showed "80.0 %". The VHAL values are the fallback while APVP is down (its scalars are dropped on disconnect).
     */
    static final int[] SOC_IDS = {SOC_APVP, SOC_PERCENT, SOC_DISPLAY};
    static final String[] SOC_SOURCES = {"HvBattSoc", "TYPE_EV_BATTERY_PERCENTAGE", "DispHvBattLvlOfChrg"};
    // Explicitly selected for the web dashboard from the supplied EVCC export.
    static final int RANGE_KM = 291504904;
    static final int ENERGY_WH = 0x11600309;
    static final int BATTERY_TEMP = 0x21607653;
    static final int BATT_CURRENT_A = 308282801;
    static final int BATT_VOLTAGE_V = 308282803;
    static final int CELL_MAX_V = 0x126005BD;
    static final int CELL_MIN_V = 0x126005BF;
    private static final int CELL_UI_ARRAY = 0x12700B9E;
    // Read-only ZCU->AP diagnostics on the same APVP subscription.
    static final int HV_TEMP_MAX_C = 308282837;
    static final int HV_TEMP_MIN_C = 308282838;
    static final int HV_TEMP_AVG_C = 308282836;
    static final int LV_BATTERY_V = 308282129;
    static final int SOC_RAW = 308282181;
    // Battery health inputs (read-only, same subscription): estimated present capacity + HV pack capacity.
    // BattCpEstimdRaw is the numerator for a derived SOH; unit unconfirmed on this car, so expose it raw.
    static final int BATT_CAP_ESTIMD = 306185030;
    static final int HV_BATT_CAP = 308282798;
    // DC-DC converter and DC charging, read-only on the same subscription.
    static final int DCDC_ACTIVE = 306185790;
    static final int DCDC_HI_A = 308282947;
    static final int DCDC_LO_A = 308282958;
    static final int DC_CHARGE_STATE = 306185644;
    static final int DC_CHARGE_KW = 308282795;
    // HV load breakdown and ISG bus. The three PwrCns/PwrAct counters are watts (HvConvPwrAct 620 against the measured
    // DC-DC 13.6 V x 44 A on 2026-09-29); TotDrvPwrAct is logged raw, scale unknown.
    static final int CABIN_THERM_W = 306184675;
    static final int BATT_THERM_W = 306184674;
    static final int DCDC_W = 306184676;
    static final int ISG_CURRENT_A = 308281832;
    static final int ISG_VOLTAGE_V = 308282990;
    static final int TOT_DRIVE_PWR = 306184741;
    // Energy-flow tab (read-only, same subscription): HV relay, on-board charger, plug handles, charge lid, session
    // energy / ETA / target SOC, V2L output, warnings. Exposed raw under "flow" in the JSON; enums decoded in the page.
    static final int[] FLOW_IDS = {306185657, 306185799, 308282952, 308282950, 306185797, 306185645, 306184632, 306184633,
            308282806, 306185647, 308282987, 291504192, 308282946, 308282944, 306185807, 306185808, 306185842, 306185663};
    static final String[] FLOW_KEYS = {"relay", "obcState", "obcV", "obcA", "obcHandle", "dcHandle", "lidAc", "lidDc",
            "chargeKwh", "chargeEtaMin", "driveEtaMin", "targetSoc", "v2lV", "v2lA", "dischargeWarn", "dischargeFault", "fullChargeCaution",
            "cellMaxNo"}; // HvBattVoltMaxSerlNr: number (1-118) of the BMS's highest cell
    /** Per-card freshness for the flow page: key -> property whose arrival time is reported as ageMs. */
    private static final String[] AGE_KEYS = {"pack", "motor", "cabin", "therm", "dcdc", "lv", "chg", "dc", "v2l", "relay"};
    private static final int[] AGE_IDS = {308282801, ISG_CURRENT_A, CABIN_THERM_W, BATT_THERM_W, DCDC_W, LV_BATTERY_V, 308282950, DC_CHARGE_KW, 308282944, 306185657};

    private final Context context;
    private final LinkedHashMap<Integer, CellSample> cells = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, CellSample> observedCells = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Double> observedScalars = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Long> observedAtMs = new LinkedHashMap<>();
    /** Latest temperature per sensor 1..12 from PA_HvBattCellTinfo_Res or the plain HvBattCellTInfo pair; collected passively. */
    private final LinkedHashMap<Integer, Integer> cellTemps = new LinkedHashMap<>();
    private final Set<Integer> loggedScalarProperties = new HashSet<>();
    /** Shared VHAL stream (port 40004) that the rest of the app already listens to; attached read-only. */
    private VhalStream observer;
    private final VhalStream.Listener listener = new VhalStream.Listener() {
        @Override public void onValue(int propId, int areaId, int intValue, float floatValue, boolean isFloat) {
            acceptScalar(isFloat, propId, intValue, floatValue);
        }
        @Override public void onAvailability(int propId, int areaId, boolean available) {
            if (!available) synchronized (VehicleBatteryReader.this) { observedScalars.remove(propId); }
        }
        @Override public void onConnected(boolean connected) {
            if (!connected) synchronized (VehicleBatteryReader.this) { observedScalars.keySet().removeIf(id -> !isApvpScalar(id)); }
        }
    };
    private final ApvpBatteryStream apvp;
    private boolean apvpConnected;
    private boolean analyzing;
    private long analysisStartedAtMs;
    private long lastCellUpdateAtMs;
    private long lastObservedCellUpdateAtMs;
    private int cellPayloadCount;
    private int lastCellPayloadLength;
    private ScheduledExecutorService rangeExecutor;
    private Double probedRangeKm;
    /** VehiclePropertyStatus 0/1/2 from the probe; -1 probe failed; -2 no probe configured. */
    private int rangeStatus = -2;
    private static final Pattern PROBE_STATUS = Pattern.compile("status: (\\d+)");
    private static final Pattern PROBE_FLOAT = Pattern.compile("floatValues: \\[([-0-9.]+)\\]");

    public VehicleBatteryReader(Context context) {
        this.context = context.getApplicationContext();
        try {
            // Attach before the server's initial SendAllPropertyValuesToStream response arrives.
            ensureClient();
        } catch (Exception e) {
            Log.w(TAG, "Initial vehicle stream attachment unavailable", e);
        }
        apvp = new ApvpBatteryStream(new ApvpBatteryStream.Listener() {
            @Override public void scalar(int id, double value) { acceptScalar(true,id,0,value); }
            @Override public void cells(int[] payload) { acceptCellArray(payload); }
            @Override public void cellTemps(int[] payload) { acceptCellTempArray(payload); }
            @Override public void cellTemp(int sensor, int tempC) { acceptPlainCellTemp(sensor, tempC); }
            @Override public void connected(boolean connected) {
                synchronized (VehicleBatteryReader.this) {
                    apvpConnected=connected;
                    if (connected) { beginAnalysis(); return; }
                    observedScalars.keySet().removeIf(VehicleBatteryReader::isApvpScalar);
                    cells.clear(); observedCells.clear(); cellTemps.clear();
                    lastCellUpdateAtMs=0; lastObservedCellUpdateAtMs=0;
                    cellPayloadCount=0; lastCellPayloadLength=0;
                }
            }
        });
        beginAnalysis();
    }

    /**
     * The gRPC daemon never pushes RANGE_REMAINING, so poll car_service as root instead.
     * ponytail: one root shell every 20 s; upgrade path = declare CAR_ENERGY in the manifest and use
     * CarPropertyManager (needs a full apktool rebuild).
     */
    public synchronized void setRangeProbe(final Callable<String> probe) {
        if (rangeExecutor != null) rangeExecutor.shutdownNow();
        rangeStatus = -1;
        rangeExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "CFRangeProbe"); t.setDaemon(true); return t;
        });
        rangeExecutor.scheduleWithFixedDelay(() -> {
            double[] parsed;
            try { parsed = parseRangeProbe(probe.call()); }
            catch (Throwable t) { Log.w(TAG, "Range probe failed", t); parsed = new double[]{-1, Double.NaN}; }
            synchronized (VehicleBatteryReader.this) {
                rangeStatus = (int) parsed[0];
                probedRangeKm = Double.isNaN(parsed[1]) ? null : parsed[1];
            }
        }, 3, 20, TimeUnit.SECONDS);
    }

    /**
     * Returns {status, km}: status -1 when unparsable, km NaN unless status is 0 or 2 and 0..1500.
     * Status 2 (UNAVAILABLE) is accepted on purpose: this head unit's VHAL flags RANGE_REMAINING
     * unavailable permanently while the value tracks the dashboard (451 km on both, 2026-09-17).
     */
    static double[] parseRangeProbe(String text) {
        Matcher status = PROBE_STATUS.matcher(text == null ? "" : text);
        if (!status.find()) return new double[]{-1, Double.NaN};
        int code = Integer.parseInt(status.group(1));
        Matcher value = PROBE_FLOAT.matcher(text);
        double km = Double.NaN;
        if ((code == 0 || code == 2) && value.find()) {
            try { km = Double.parseDouble(value.group(1)); } catch (NumberFormatException ignored) {}
            if (km < 0 || km > 1500) km = Double.NaN;
        }
        return new double[]{code, km};
    }

    /** Restarts the 118-cell collection on request (POST /batt-analyze); nothing on the page calls it any more. */
    public synchronized Snapshot startAnalyzing() {
        beginAnalysis();
        return read();
    }

    /**
     * Collection is automatic and read-only: it starts with the reader, restarts on every APVP
     * reconnect and whenever read() finds no collected cell, seeded from the passively observed cells.
     */
    private synchronized void beginAnalysis() {
        cells.clear();
        cells.putAll(observedCells);
        analyzing = true;
        analysisStartedAtMs = System.currentTimeMillis();
        lastCellUpdateAtMs = lastObservedCellUpdateAtMs;
    }

    public synchronized Snapshot read() {
        if (cells.isEmpty()) beginAnalysis();
        try {
            ensureClient();
            boolean vhalConnected = observer.isConnected();
            boolean evccMode = EvccApiChannel.useEvcc();
            boolean evccConnected = evccMode && EvccApiChannel.isConnected();
            if (!vhalConnected && !apvpConnected && !evccConnected) return unavailableSnapshot();
            Map<Integer, Float> floats = VhalStream.floats();
            Map<Integer, Integer> integers = VhalStream.ints();
            int socAt = pickSoc(id -> readScalar(floats, integers, id, 0d, 100d));
            Double soc = socAt < 0 ? null : readScalar(floats, integers, SOC_IDS[socAt], 0d, 100d);
            String source = "";
            if (socAt >= 0) {
                EvccApiChannel.Reading ev = evccMode ? EvccApiChannel.reading(SOC_IDS[socAt], 0d, 100d) : null;
                source = ev != null ? ev.displaySource() : SOC_SOURCES[socAt];
            }
            Double cellMax = readScalar(floats, integers, CELL_MAX_V, 2d, 5d);
            Double cellMin = readScalar(floats, integers, CELL_MIN_V, 2d, 5d);
            if (cellMax == null) cellMax = readApvpScalar(ApvpBatteryStream.CELL_U_MAX, 2d, 5d);
            if (cellMin == null) cellMin = readApvpScalar(ApvpBatteryStream.CELL_U_MIN, 2d, 5d);
            if (cellMax != null && cellMin != null && (cellMax < cellMin || cellMax - cellMin > 1d)) {
                cellMax = null;
                cellMin = null;
            }
            if (cellMax != null) VehicleProfile.observeCellMax(cellMax); // the chemistry: an LFP cell never passes 3.65 V
            Double battVoltage = readApvpScalar(BATT_VOLTAGE_V, 0d, 1000d);
            Double battCurrent = readApvpScalar(BATT_CURRENT_A, -1000d, 1000d);
            EvccApiChannel.Reading evRange = evccMode ? EvccApiChannel.reading(RANGE_KM, 0d, 1500d) : null;
            Double vhalRange = evRange != null ? null : reading(floats, integers, RANGE_KM, 0d, 1500d);
            Double range = pickRange(evRange, vhalRange, probedRangeKm);
            String rangeSource = evRange != null ? evRange.displaySource()
                    : vhalRange != null ? "VHAL cache" : probedRangeKm != null ? "car_service" : "";
            // DcDcActvd: 1 = ConversionToLVSide (on); DCChrgSt: 0 = Idle, otherwise charging via DC.
            Double dcdcActive = readScalar(floats, integers, DCDC_ACTIVE, 0d, 255d);
            Double dcChargeState = readScalar(floats, integers, DC_CHARGE_STATE, 0d, 255d);
            // energy left: the first source CarSignals has (EVCC when enabled, BMS over CAN, then the car's VHAL value)
            CarSignals.Value left = CarSignals.get(CarSignals.Q.ENERGY_LEFT);
            Double leftWh = left.known() ? packEnergy(left.v, soc) : null;
            String leftFrom = leftWh == null ? "" : (left.source.startsWith("CAN") || left.source.contains("HvBattEgyAvlDcha1")) ? "bms" : "car";
            List<CellSample> evccCells = evccMode ? EvccApiChannel.cells() : Collections.emptyList();
            List<CellSample> snapCells = !evccCells.isEmpty() ? evccCells : cellSnapshot();
            long snapCellAt = !evccCells.isEmpty() ? EvccApiChannel.lastCellUpdateAtMs() : lastCellUpdateAtMs;
            List<CellTemp> evccTemps = evccMode ? EvccApiChannel.cellTemps() : Collections.emptyList();
            List<CellTemp> snapTemps = !evccTemps.isEmpty() ? evccTemps : cellTempSnapshot();
            return new Snapshot(true, soc, source, range, rangeStatus, rangeSource, leftWh, leftFrom,
                    readScalar(floats, integers, BATTERY_TEMP, -40d, 120d), battVoltage, battCurrent,
                    powerKw(battVoltage, battCurrent), cellMax, cellMin, snapCells, analyzing,
                    analysisStartedAtMs, snapCellAt, cellPayloadCount, lastCellPayloadLength,
                    readScalar(floats, integers, HV_TEMP_MAX_C, -40d, 120d),
                    readScalar(floats, integers, HV_TEMP_MIN_C, -40d, 120d),
                    readScalar(floats, integers, HV_TEMP_AVG_C, -40d, 120d),
                    readScalar(floats, integers, LV_BATTERY_V, 6d, 20d),
                    readScalar(floats, integers, SOC_RAW, 0d, 100d), snapTemps,
                    dcdcActive == null ? null : dcdcActive != 0d,
                    readScalar(floats, integers, DCDC_HI_A, 0d, 50d), readScalar(floats, integers, DCDC_LO_A, 0d, 300d),
                    dcChargeState == null ? null : dcChargeState.intValue(),
                    readScalar(floats, integers, DC_CHARGE_KW, 0d, 400d),
                    readScalar(floats, integers, CABIN_THERM_W, 0d, 40000d), readScalar(floats, integers, BATT_THERM_W, 0d, 40000d),
                    readScalar(floats, integers, DCDC_W, 0d, 10000d), readScalar(floats, integers, ISG_CURRENT_A, -1000d, 1000d),
                    readScalar(floats, integers, ISG_VOLTAGE_V, 0d, 1000d), readScalar(floats, integers, TOT_DRIVE_PWR, -1000000d, 1000000d),
                    readScalar(floats, integers, BATT_CAP_ESTIMD, 0d, 1000000d), readScalar(floats, integers, HV_BATT_CAP, 0d, 1000000d),
                    (apvpConnected || evccConnected) ? flowJson(evccMode) : "{}");
        } catch (Exception e) {
            Log.w(TAG, "Battery stream cache unavailable", e);
            return unavailableSnapshot();
        }
    }

    /**
     * Energy left when neither the BMS (CAN) nor the car (VHAL) gave one: the last BMS window seen x SOC, shown with
     * "≈"; null without a SOC or before any BMS window was seen.
     */
    static Double estimatedEnergyWh(Double soc) {
        double perSoc = VehicleProfile.whPerSoc();
        return soc == null || !Double.isFinite(perSoc) ? null : perSoc * soc;
    }

    /**
     * The car's pack energy (Wh); null when it does not report one. The Galaxy E5 keeps EV_BATTERY_LEVEL at 0.0 with
     * any SOC (EVCC logs and the car, 2026-12), so a zero with a SOC above 1 % means "not reported", never an empty pack.
     */
    static Double packEnergy(Double wh, Double soc) {
        if (wh == null) return null;
        return wh <= 0 && (soc == null || soc > 1) ? null : wh;
    }

    private synchronized void ensureClient() {
        if (observer != null) return;
        observer = VhalStream.shared();
        observer.addListener(listener);
        Log.i(TAG, "Read-only battery observer attached");
    }

    private synchronized void acceptScalar(boolean floating, int propertyId, Number integerValue,
                                           Number floatValue) {
        if (!isTrackedScalar(propertyId)) return;
        double value = floating ? floatValue.doubleValue() : integerValue.doubleValue();
        if (Double.isFinite(value)) {
            if (propertyId == HV_BATT_CAP) VehicleProfile.observeCapacity(value);
            if (propertyId == ApvpBatteryStream.SENSOR_COUNT) VehicleProfile.observeSensorCount((int) value);
            observedScalars.put(propertyId, value);
            observedAtMs.put(propertyId, System.currentTimeMillis());
            if (loggedScalarProperties.add(propertyId))
                Log.i(TAG, "Observed battery property " + propertyId + " = " + value);
        }
    }

    private static boolean isTrackedScalar(int propertyId) {
        return propertyId == SOC_PERCENT || propertyId == SOC_DISPLAY || propertyId == SOC_APVP ||
                propertyId == RANGE_KM || propertyId == ENERGY_WH || propertyId == BATTERY_TEMP ||
                propertyId == CELL_MAX_V || propertyId == CELL_MIN_V || isApvpScalar(propertyId);
    }

    /** Scalars that arrive on the APVP subscription (dropped together when it disconnects). */
    private static boolean isApvpScalar(int propertyId) {
        return propertyId == BATT_CURRENT_A || propertyId == BATT_VOLTAGE_V ||
                propertyId == HV_TEMP_MAX_C || propertyId == HV_TEMP_MIN_C || propertyId == HV_TEMP_AVG_C ||
                propertyId == LV_BATTERY_V || propertyId == SOC_RAW || propertyId == SOC_APVP ||
                propertyId == DCDC_ACTIVE || propertyId == DCDC_HI_A || propertyId == DCDC_LO_A ||
                propertyId == DC_CHARGE_STATE || propertyId == DC_CHARGE_KW ||
                propertyId == CABIN_THERM_W || propertyId == BATT_THERM_W || propertyId == DCDC_W ||
                propertyId == ISG_CURRENT_A || propertyId == ISG_VOLTAGE_V || propertyId == TOT_DRIVE_PWR ||
                propertyId == BATT_CAP_ESTIMD || propertyId == HV_BATT_CAP || isFlowId(propertyId) ||
                propertyId == ApvpBatteryStream.CELL_U_MAX || propertyId == ApvpBatteryStream.CELL_U_MIN ||
                propertyId == ApvpBatteryStream.SENSOR_COUNT || propertyId == ApvpBatteryStream.RANGE_MODE ||
                propertyId == ApvpBatteryStream.FULL_RANGE || propertyId == ApvpBatteryStream.RATED_REMAIN ||
                propertyId == ApvpBatteryStream.SPEED_MS;
    }

    private static boolean isFlowId(int propertyId) {
        for (int id : FLOW_IDS) if (id == propertyId) return true;
        return false;
    }

    /** {"relay":1,...,"ageMs":{"pack":800,...}} from EVCC (when enabled) with per-signal fallback to native APVP. */
    private synchronized String flowJson(boolean evccMode) {
        StringBuilder b = new StringBuilder("{");
        for (int i = 0; i < FLOW_IDS.length; i++)
            b.append(i > 0 ? "," : "").append('"').append(FLOW_KEYS[i]).append("\":")
             .append(Snapshot.number(readApvpScalar(FLOW_IDS[i], -1e9, 1e9)));
        // range display mode (1 rated, 2 dynamic) and the full-charge range under it
        b.append(",\"rangeMode\":").append(Snapshot.number(readApvpScalar(ApvpBatteryStream.RANGE_MODE, 0, 10)))
         .append(",\"fullRangeKm\":").append(Snapshot.number(readApvpScalar(ApvpBatteryStream.FULL_RANGE, 1, 2000)));
        b.append(",\"ratedRemainKm\":").append(Snapshot.number(readApvpScalar(ApvpBatteryStream.RATED_REMAIN, 0, 2000)));
        b.append(",\"ageMs\":{");
        long now = System.currentTimeMillis();
        for (int i = 0; i < AGE_IDS.length; i++) {
            Long at = null;
            if (evccMode) {
                EvccApiChannel.Reading r = EvccApiChannel.reading(AGE_IDS[i], -1e9, 1e9);
                if (r != null && r.updatedAtMs > 0) at = r.updatedAtMs;
            }
            if (at == null) at = observedAtMs.get(AGE_IDS[i]);
            b.append(i > 0 ? "," : "").append('"').append(AGE_KEYS[i]).append("\":").append(at == null ? "null" : String.valueOf(Math.max(0, now - at)));
        }
        return b.append("}}").toString();
    }

    private synchronized void acceptCellTempArray(int[] raw) {
        int[] decoded = decodeCellTemp(raw);
        if (decoded == null) return;
        Integer previous = cellTemps.put(decoded[0], decoded[1]);
        VehicleProfile.observeSensorNumber(decoded[0]);
        if (previous == null)
            Log.i(TAG, "Cell temperature sensor " + decoded[0] + " = " + decoded[1] + " C, total " +
                    cellTemps.size() + "/" + VehicleProfile.sensorCount());
    }

    /**
     * Plain HvBattCellTInfo multiplex (firmware without the struct). Whole degrees C, no offset: on build 244520 every
     * sensor read 20 while the float HvBattTMax/TMin read 20.5. Sensors 5-12 are coolant, bus bars, BMS board and
     * air, so no pack min/max bound applies; cellTempPair already limits it to -40..120.
     */
    private synchronized void acceptPlainCellTemp(int sensor, int tempC) {
        Integer previous = cellTemps.put(sensor, tempC);
        VehicleProfile.observeSensorNumber(sensor);
        if (previous == null)
            Log.i(TAG, "Cell temperature sensor " + sensor + " = " + tempC + " C (plain signals), total " +
                    cellTemps.size() + "/" + VehicleProfile.sensorCount());
    }

    /** PA_HvBattCellTinfo_Res data[6] = valid, temp+40, sensor 1..HvBattCellTNr, 0, 0, 0; returns {sensor, degC} or null. */
    static int[] decodeCellTemp(int[] raw) {
        if (raw == null || raw.length < 3) return null;
        int valid = byteValue(raw[0]), offsetTemp = byteValue(raw[1]), sensor = byteValue(raw[2]);
        int temp = offsetTemp - 40;
        if (valid != 1 || sensor < 1 || sensor > VehicleProfile.MAX_SENSORS || offsetTemp < 0 ||
                temp < -40 || temp > 120) return null;
        return new int[]{sensor, temp};
    }

    private synchronized List<CellTemp> cellTempSnapshot() {
        ArrayList<CellTemp> out = new ArrayList<>();
        for (int sensor = 1; sensor <= VehicleProfile.MAX_SENSORS; sensor++) {
            Integer temp = cellTemps.get(sensor);
            if (temp != null) out.add(new CellTemp(sensor, temp));
        }
        return out;
    }

    private synchronized void acceptCellArray(int[] raw) {
        DecodedCells struct = decodeCells(raw);
        if (struct.cellCount > 0) VehicleProfile.observeCells(struct.cellCount);
        List<CellSample> decoded = struct.cells;
        cellPayloadCount++;
        lastCellPayloadLength = raw == null ? 0 : raw.length;
        if (decoded.isEmpty()) {
            if (cellPayloadCount == 1)
                Log.i(TAG, "Cell struct received: " + lastCellPayloadLength +
                        " integers, no valid six-byte record decoded");
            return;
        }
        int previousCount = observedCells.size();
        long now = System.currentTimeMillis();
        for (CellSample sample : decoded) {
            observedCells.put(sample.cell, sample);
            if (analyzing) cells.put(sample.cell, sample);
        }
        lastObservedCellUpdateAtMs = now;
        if (analyzing) lastCellUpdateAtMs = now;
        if (observedCells.size() != previousCount || cellPayloadCount == 1)
            Log.i(TAG, "Cell struct received: " + lastCellPayloadLength + " integers, decoded " +
                    decoded.size() + " records, total " + observedCells.size() + "/" +
                    VehicleProfile.cellCount());
    }

    private synchronized List<CellSample> cellSnapshot() {
        ArrayList<CellSample> out = new ArrayList<>(cells.values());
        Collections.sort(out, new Comparator<CellSample>() {
            @Override public int compare(CellSample a, CellSample b) { return a.cell - b.cell; }
        });
        return out;
    }

    /** Decodes the observed 24-byte payload: valid, U1, U2, U3, U4 high, U4 low. */
    /**
     * PA_HvBattCellUIInfo_Res: records of six bytes {valid, frame, frames, number, value high, value low}; value =
     * 13 bits of mV (the low 3 bits are flags). frames = cells + 3 on every record. Frame 0 carries the cell count in
     * number (and the pack voltage in 0.1 V), frame 1 the highest cell (number, mV), frame 2 the lowest, frame 3.. the
     * cells, number = frame - 2. Checked on 468 records from EX5 and Galaxy E5 logs (116 / 118 / 134 cells).
     * Until 1.6.6 the frame was read as the cell number: cells 1-2 showed the max/min record and the last two were lost.
     */
    static List<CellSample> decodeCellSamples(int[] raw) { return decodeCells(raw).cells; }

    static final class DecodedCells {
        final List<CellSample> cells = new ArrayList<>();
        /** From frame 0, else frames - 3 of any valid record; 0 when unknown. */
        int cellCount;
    }

    static DecodedCells decodeCells(int[] raw) {
        DecodedCells best = new DecodedCells();
        if (raw == null || raw.length < 6) return best;
        int lastOffset = Math.min(5, raw.length - 6);
        for (int offset = 0; offset <= lastOffset; offset++) {
            DecodedCells candidate = new DecodedCells();
            int records = 0;
            for (int i = offset; i + 5 < raw.length; i += 6) {
                int valid = byteValue(raw[i]), frame = byteValue(raw[i + 1]), frames = byteValue(raw[i + 2]);
                int number = byteValue(raw[i + 3]), high = byteValue(raw[i + 4]), low = byteValue(raw[i + 5]);
                if (valid != 1 || frame < 0 || frames < 4 || number < 0 || high < 0 || low < 0 || frame >= frames) continue;
                int cells = frames - 3;
                if (cells > VehicleProfile.MAX_CELLS) continue;
                records++;
                int packed = (high << 8) | low, millivolts = packed >>> 3;
                if (frame == 0) {
                    if (number == cells) candidate.cellCount = cells;
                    continue;
                }
                if (candidate.cellCount == 0) candidate.cellCount = cells;
                if (frame < 3 || number != frame - 2 || number > cells) continue; // 1 = highest, 2 = lowest
                if (millivolts >= 2000 && millivolts <= 5000)
                    candidate.cells.add(new CellSample(number, frames, frame, millivolts, packed & 7));
            }
            if (records > 0 && (candidate.cells.size() > best.cells.size() || best.cellCount == 0)) best = candidate;
        }
        return best;
    }

    private static int byteValue(int value) { return value >= -128 && value <= 255 ? value & 0xff : -1; }

    static Double value(Map<Integer, ?> values, int id, double low, double high) {
        Object raw = values == null ? null : values.get(id);
        if (!(raw instanceof Number)) return null;
        double number = ((Number) raw).doubleValue();
        return Double.isFinite(number) && number >= low && number <= high ? number : null;
    }

    private synchronized Double readScalar(Map<Integer, ?> floats, Map<Integer, ?> integers, int id,
                                           double low, double high) {
        if (EvccApiChannel.useEvcc()) {
            Double ev = EvccApiChannel.scalar(id, low, high);
            if (ev != null) return ev;
        }
        return reading(floats, integers, id, low, high);
    }

    private synchronized Double readApvpScalar(int id, double low, double high) {
        if (EvccApiChannel.useEvcc()) {
            Double ev = EvccApiChannel.scalar(id, low, high);
            if (ev != null) return ev;
        }
        return apvpConnected ? value(observedScalars, id, low, high) : null;
    }

    private synchronized Double reading(Map<Integer, ?> floats, Map<Integer, ?> integers, int id,
                                        double low, double high) {
        Double found = value(observedScalars, id, low, high);
        if (found == null) found = value(floats, id, low, high);
        if (found == null) found = value(integers, id, low, high);
        return found;
    }

    /** Native-only reading (ignores EVCC), for Settings fallback diagnostics. */
    synchronized Double nativeScalar(int id, double low, double high) {
        if (isApvpScalar(id)) return apvpConnected ? value(observedScalars, id, low, high) : null;
        return reading(VhalStream.floats(), VhalStream.ints(), id, low, high);
    }

    synchronized boolean vhalConnected() { return observer != null && observer.isConnected(); }
    synchronized boolean apvpConnected() { return apvpConnected; }
    synchronized int nativeCellCount() { return cells.size(); }
    synchronized int nativeCellTempCount() { return cellTemps.size(); }

    synchronized int nativeApvpScalarCount() {
        if (!apvpConnected) return 0;
        int n = 0;
        for (Integer id : observedScalars.keySet()) if (id != null && isApvpScalar(id)) n++;
        return n;
    }

    synchronized Double nativeRangeKm() {
        Double v = reading(VhalStream.floats(), VhalStream.ints(), RANGE_KM, 0d, 1500d);
        return v != null ? v : probedRangeKm;
    }

    synchronized String nativeRangeSource() {
        Double v = reading(VhalStream.floats(), VhalStream.ints(), RANGE_KM, 0d, 1500d);
        return v != null ? "VHAL RANGE_REMAINING" : probedRangeKm != null ? "CarPropertyManager RANGE_REMAINING" : "";
    }

    /** Picks range (km) from EVCC, else VHAL cache, else CarPropertyManager probe; never auto-unboxes a null Double. */
    static Double pickRange(EvccApiChannel.Reading evRange, Double vhalRange, Double probedRange) {
        if (evRange != null && Double.isFinite(evRange.value)) return evRange.value;
        return vhalRange != null ? vhalRange : probedRange;
    }

    /** Index into SOC_IDS of the first SOC that reads (in range), -1 when none does. */
    static int pickSoc(java.util.function.IntFunction<Double> read) {
        for (int i = 0; i < SOC_IDS.length; i++) if (read.apply(SOC_IDS[i]) != null) return i;
        return -1;
    }

    /**
     * Pack power now (kW, + out of the pack) from the cached voltage and current the snapshot uses; null when no channel
     * is connected or either is missing. Cheap (no snapshot, no I/O): BatteryLogger reads it every second.
     */
    synchronized Double packPowerKw() {
        boolean evccLive = EvccApiChannel.useEvcc() && EvccApiChannel.isConnected();
        if (!apvpConnected && !evccLive) return null;
        return powerKw(readApvpScalar(BATT_VOLTAGE_V, 0d, 1000d), readApvpScalar(BATT_CURRENT_A, -1000d, 1000d));
    }

    static Double powerKw(Double voltageV, Double currentA) {
        if (voltageV == null || currentA == null) return null;
        double power = voltageV * currentA / 1000d;
        return Double.isFinite(power) ? power : null;
    }

    /**
     * Most recent arrival time (epoch ms, this device's clock) of any tracked reading, cell or scalar;
     * 0 before any data has ever arrived. The page compares it to its own clock to show data freshness and
     * flag stale values. Read-only: this only reports observation times already recorded by the stream.
     */
    public synchronized long lastUpdatedMs() {
        long max = Math.max(lastObservedCellUpdateAtMs, lastCellUpdateAtMs);
        for (Long at : observedAtMs.values()) if (at != null && at > max) max = at;
        long ev = EvccApiChannel.lastUpdatedMs();
        return Math.max(max, ev);
    }

    /** An APVP scalar by the app's key (ApvpBatteryStream ids), null when missing, out of range or the stream is down. */
    synchronized Double apvpValue(int key, double low, double high) {
        return apvpConnected ? value(observedScalars, key, low, high) : null;
    }

    public void close() {
        apvp.close();
        synchronized (this) {
            if (rangeExecutor != null) rangeExecutor.shutdownNow();
            if (observer != null) { observer.removeListener(listener); observer = null; }
        }
    }

    private synchronized Snapshot unavailableSnapshot() {
        return new Snapshot(false, null, "", null, rangeStatus, "", null, "", null, null, null, null, null, null,
                cellSnapshot(), analyzing, analysisStartedAtMs, lastCellUpdateAtMs,
                cellPayloadCount, lastCellPayloadLength, null, null, null, null, null, cellTempSnapshot(),
                null, null, null, null, null, null, null, null, null, null, null, null, null, "{}");
    }

    public static final class Snapshot {
        public final boolean streamConnected;
        public final Double soc, rangeKm, energyWh, batteryTempC, battVoltageV, battCurrentA,
                battPowerKw, cellMaxV, cellMinV, battTempMaxC, battTempMinC, battTempAvgC, lvBatteryV, socRaw,
                dcdcHiA, dcdcLoA, dcChargeKw;
        /** HvCabinThermPwrCns, HvBattThermPwrCns, HvConvPwrAct (W); IsgIDc (A), IsgUDc (V); TotDrvPwrAct raw (log only). */
        public final Double cabinThermW, battThermW, dcdcW, isgCurrentA, isgVoltageV, totDrivePwr;
        /** BattCpEstimdRaw (present capacity estimate, raw) and HvBattCap; SOH = battCapEstimd / nominal. */
        public final Double battCapEstimd, hvBattCap;
        /** Pre-serialised energy-flow scalars (see FLOW_KEYS) plus per-card ageMs; "{}" when the APVP stream is down. */
        public final String flowJson;
        /** DcDcActvd == 1 (ConversionToLVSide); null until seen. */
        public final Boolean dcdcOn;
        /** DCChrgSt raw enum, 0 = Idle; null until seen. */
        public final Integer dcChargeState;
        public final List<CellTemp> cellTemps;
        public final int cellTempCount;
        public final String socSource, rangeSource;
        /** "bms" (CAN HvBattEgyAvlDcha1), "car" (VHAL EV_BATTERY_LEVEL) or "" (none: estimated from the SOC). */
        public final String energySource;
        public final int rangeStatus;
        public final List<CellSample> cells;
        public final boolean analyzing, analysisComplete;
        public final long analysisStartedAtMs, lastCellUpdateAtMs;
        public final int cellPayloadCount, lastCellPayloadLength;

        Snapshot(boolean streamConnected, Double soc, String socSource, Double rangeKm, int rangeStatus,
                 String rangeSource, Double energyWh, String energySource, Double batteryTempC, Double battVoltageV, Double battCurrentA, Double battPowerKw,
                 Double cellMaxV, Double cellMinV, List<CellSample> cells, boolean analyzing,
                 long analysisStartedAtMs, long lastCellUpdateAtMs, int cellPayloadCount,
                 int lastCellPayloadLength, Double battTempMaxC, Double battTempMinC, Double battTempAvgC,
                 Double lvBatteryV, Double socRaw, List<CellTemp> cellTemps, Boolean dcdcOn, Double dcdcHiA,
                 Double dcdcLoA, Integer dcChargeState, Double dcChargeKw, Double cabinThermW, Double battThermW,
                 Double dcdcW, Double isgCurrentA, Double isgVoltageV, Double totDrivePwr,
                 Double battCapEstimd, Double hvBattCap, String flowJson) {
            this.streamConnected = streamConnected;
            this.soc = soc; this.socSource = socSource; this.rangeKm = rangeKm; this.energyWh = energyWh;
            this.energySource = energySource;
            this.rangeStatus = rangeStatus; this.rangeSource = rangeSource;
            this.batteryTempC = batteryTempC; this.battVoltageV = battVoltageV;
            this.battCurrentA = battCurrentA; this.battPowerKw = battPowerKw;
            this.cellMaxV = cellMaxV; this.cellMinV = cellMinV;
            this.cells = cells;
            this.analyzing = analyzing;
            this.analysisComplete = cells.size() >= VehicleProfile.cellCount();
            this.analysisStartedAtMs = analysisStartedAtMs;
            this.lastCellUpdateAtMs = lastCellUpdateAtMs;
            this.cellPayloadCount = cellPayloadCount;
            this.lastCellPayloadLength = lastCellPayloadLength;
            this.battTempMaxC = battTempMaxC; this.battTempMinC = battTempMinC; this.battTempAvgC = battTempAvgC;
            this.lvBatteryV = lvBatteryV; this.socRaw = socRaw;
            this.cellTemps = cellTemps;
            this.cellTempCount = cellTemps.size();
            this.dcdcOn = dcdcOn; this.dcdcHiA = dcdcHiA; this.dcdcLoA = dcdcLoA;
            this.dcChargeState = dcChargeState; this.dcChargeKw = dcChargeKw;
            this.cabinThermW = cabinThermW; this.battThermW = battThermW; this.dcdcW = dcdcW;
            this.isgCurrentA = isgCurrentA; this.isgVoltageV = isgVoltageV; this.totDrivePwr = totDrivePwr;
            this.battCapEstimd = battCapEstimd; this.hvBattCap = hvBattCap;
            this.flowJson = flowJson;
        }

        public String toJson() {
            return "{\"streamConnected\":" + streamConnected + ",\"soc\":" + number(soc) +
                    ",\"socSource\":\"" + socSource + "\",\"rangeKm\":" + number(rangeKm) +
                    ",\"rangeStatus\":" + rangeStatus + ",\"rangeSource\":\"" + rangeSource + "\"" +
                    ",\"energyWh\":" + number(energyWh) +
                    ",\"energySource\":\"" + energySource + "\"" +
                    ",\"energyEstWh\":" + number(energyWh != null ? null : estimatedEnergyWh(soc)) +
                    ",\"batteryTempC\":" + number(batteryTempC) +
                    ",\"battVoltageV\":" + number(battVoltageV) +
                    ",\"battCurrentA\":" + number(battCurrentA) +
                    ",\"battPowerKw\":" + number(battPowerKw) +
                    ",\"cellMaxV\":" + number(cellMaxV) + ",\"cellMinV\":" + number(cellMinV) +
                    ",\"expectedCellCount\":" + VehicleProfile.cellCount() +
                    ",\"vehicle\":" + VehicleProfile.json() +
                    ",\"analyzing\":" + analyzing + ",\"analysisComplete\":" + analysisComplete +
                    ",\"analysisStartedAtMs\":" + analysisStartedAtMs +
                    ",\"lastCellUpdateAtMs\":" + lastCellUpdateAtMs +
                    ",\"cellPayloadCount\":" + cellPayloadCount +
                    ",\"lastCellPayloadLength\":" + lastCellPayloadLength +
                    ",\"cells\":" + cellsJson(cells) +
                    ",\"battTempMaxC\":" + number(battTempMaxC) + ",\"battTempMinC\":" + number(battTempMinC) +
                    ",\"battTempAvgC\":" + number(battTempAvgC) + ",\"lvBatteryV\":" + number(lvBatteryV) +
                    ",\"socRaw\":" + number(socRaw) +
                    ",\"expectedCellTempCount\":" + VehicleProfile.sensorCount() +
                    ",\"cellTempCount\":" + cellTempCount + ",\"cellTemps\":" + cellsJson(cellTemps) +
                    ",\"dcdcOn\":" + dcdcOn + ",\"dcdcHiA\":" + number(dcdcHiA) + ",\"dcdcLoA\":" + number(dcdcLoA) +
                    ",\"dcChargeState\":" + dcChargeState + ",\"dcChargeKw\":" + number(dcChargeKw) +
                    ",\"cabinThermW\":" + number(cabinThermW) + ",\"battThermW\":" + number(battThermW) + ",\"dcdcW\":" + number(dcdcW) +
                    ",\"isgCurrentA\":" + number(isgCurrentA) + ",\"isgVoltageV\":" + number(isgVoltageV) + ",\"totDrivePwr\":" + number(totDrivePwr) +
                    ",\"battCapEstimd\":" + number(battCapEstimd) + ",\"hvBattCap\":" + number(hvBattCap) +
                    ",\"flow\":" + flowJson + "}";
        }

        private static String cellsJson(List<?> cells) {
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < cells.size(); i++) {
                if (i > 0) out.append(',');
                Object c = cells.get(i);
                out.append(c instanceof CellTemp ? ((CellTemp) c).toJson() : ((CellSample) c).toJson());
            }
            return out.append(']').toString();
        }

        private static String number(Double value) {
            return value == null ? "null" : String.format(Locale.US, "%.3f", value);
        }
    }

    public static final class CellSample {
        public final int cell, u2, u3, millivolts, flags;
        CellSample(int cell, int u2, int u3, int millivolts, int flags) {
            this.cell = cell; this.u2 = u2; this.u3 = u3;
            this.millivolts = millivolts; this.flags = flags;
        }
        String toJson() {
            return "{\"cell\":" + cell + ",\"u2\":" + u2 + ",\"u3\":" + u3 +
                    ",\"millivolts\":" + millivolts + ",\"flags\":" + flags + "}";
        }
    }

    public static final class CellTemp {
        public final int sensor, tempC;
        CellTemp(int sensor, int tempC) { this.sensor = sensor; this.tempC = tempC; }
        String toJson() { return "{\"sensor\":" + sensor + ",\"tempC\":" + tempC + "}"; }
    }
}
