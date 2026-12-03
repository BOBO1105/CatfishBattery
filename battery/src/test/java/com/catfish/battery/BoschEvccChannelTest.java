package com.catfish.battery;

import static org.junit.Assert.*;
import com.catfish.battery.EvccApiProtocol.*;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class BoschEvccChannelTest {
    @Before public void setup() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.G733);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        source(Status.AVAILABLE, 1);
    }
    @After public void cleanup() {
        EvccApiChannel.resetForTest(); VehicleProfile.reset();
        VhalStream.floats().clear(); VhalStream.ints().clear();
    }
    private static void source(String state, long generation) {
        EvccApiChannel.handleSourceState(0, new SourceState(Source.ADAPT_API, state, "", generation, 1000));
    }
    private static PropertyRecord record(String name, double number, String type, boolean initialized, long generation) {
        PropertySelector selector = new PropertySelector(null, name, Source.ADAPT_API, 0, null);
        PropertyDescriptor descriptor = new PropertyDescriptor(Source.ADAPT_API, 123, "", Collections.emptyList(), "", name,
                null, "", "", 0, "", type, "R", "", Collections.emptyList(), null, generation);
        Value value = new Value(ValueType.DOUBLE, null, null, number, null, null, "", initialized, Status.AVAILABLE, 1000);
        return new PropertyRecord("", selector, Source.ADAPT_API, descriptor, value, Status.AVAILABLE, "", Collections.emptyList());
    }
    private static void accept(String name, double number) {
        EvccApiChannel.acceptRecord(record(name, number, "FLOAT", true, 1), 2000);
    }
    private static final String SOC = "SETTING_FUNC_HV_BATT_EGY_SOC";

    @Test public void subscribesOnlyEnabledSourcesAndACompactNameWhitelist() {
        assertTrue(EvccApiChannel.buildSelectors(Collections.emptyList()).isEmpty());
        assertTrue(EvccApiChannel.buildSelectors(Collections.singletonList(new SourceState(Source.CAPI, Status.AVAILABLE, "", 1, 0))).isEmpty());
        List<PropertySelector> list = EvccApiChannel.buildSelectors(Collections.singletonList(new SourceState(Source.ADAPT_API, Status.AVAILABLE, "", 1, 0)));
        assertEquals(BoschBatterySignals.SIGNALS.size(), list.size());
        assertTrue(list.size() < 16);
        for (PropertySelector s : list) {
            assertNull(s.id); assertEquals(Source.ADAPT_API, s.source); assertEquals(Integer.valueOf(0), s.areaId);
            assertFalse(s.name.isEmpty());
        }
    }

    @Test public void normalizesOnlyVerifiedFieldsAndNeverFallsThroughToE245() {
        accept(SOC, 43);
        assertEquals(43, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_BMS).known());
        accept("SENSOR_TYPE_CAR_SPEED", 10);
        assertEquals(36, CarSignals.value(CarSignals.Q.SPEED), 1e-6);
        accept("SENSOR_TYPE_GEAR", 2097696);
        assertEquals(8, CarSignals.value(CarSignals.Q.GEAR), 0);
        EvccApiChannel.acceptRecord(record("CHARGE_FUNC_CHARGING_PLUG_STATE", 605225489, "Enum", true, 1), 2000);
        assertEquals(0, EvccApiChannel.scalar(BoschBatterySignals.CONNECTOR_STATE, 0, 4), 0);
        accept("SENSOR_TYPE_ODOMETER", 12000);
        assertEquals(12000, CarSignals.value(CarSignals.Q.ODOMETER), 0);
        accept("SENSOR_TYPE_ENDURANCE_MILEAGE_EV", 54);
        accept("SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL", 127);
        assertEquals(54, EvccApiChannel.scalar(VehicleBatteryReader.EV_RANGE_KM, 0, 1500), 0);
        assertEquals(127, EvccApiChannel.scalar(VehicleBatteryReader.FUEL_RANGE_KM, 0, 2000), 0);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.RANGE_KM, 0, 3000)); // Combined range never shadows EV.
        accept("HYBRID_FUNC_BATTERY_SOC", .85);
        assertEquals(43, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        VhalStream.floats().put(VehicleBatteryReader.BATT_VOLTAGE_V, 333f);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.BATT_VOLTAGE_V, 0, 1000));
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.NATIVE, EvccApiChannel.State.DISABLED);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
    }

    @Test public void refusesWrongSourceAreaOrIdentityEvenWithMatchingRequest() {
        PropertyRecord good = record(SOC, 43, "INT32", true, 1);
        PropertyDescriptor wrongArea = new PropertyDescriptor(Source.ADAPT_API, 123, "", Collections.emptyList(), "", SOC,
                null, "", "", 1, "", "INT32", "R", "", Collections.emptyList(), null, 1);
        EvccApiChannel.acceptRecord(new PropertyRecord("", good.requestedSelector, Source.ADAPT_API, wrongArea,
                good.value, Status.AVAILABLE, "", Collections.emptyList()), 2000);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        EvccApiChannel.acceptRecord(new PropertyRecord("", good.requestedSelector, Source.CAPI, good.descriptor,
                good.value, Status.AVAILABLE, "", Collections.emptyList()), 2000);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        PropertyRecord hold = record("HYBRID_FUNC_BATTERY_SOC", 85, "INT32", true, 1);
        EvccApiChannel.acceptRecord(new PropertyRecord("", good.requestedSelector, Source.ADAPT_API, hold.descriptor,
                hold.value, Status.AVAILABLE, "", Collections.emptyList()), 2000);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
    }

    @Test public void invalidOrOpaqueValuesClearTheirPriorReading() {
        accept(SOC, 43);
        EvccApiChannel.acceptRecord(record(SOC, 44, "BYTES", true, 1), 3000);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        accept(SOC, 43);
        EvccApiChannel.acceptRecord(record(SOC, 44, "INT32", false, 1), 3000);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        accept(SOC, 430);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        accept(SOC, 0);
        assertEquals(0, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0); // Valid zero is distinct from uninitialized.
    }

    @Test public void disconnectAndGenerationChangesDropOldValuesAndLateCallbacks() {
        accept(SOC, 43);
        source(Status.UNAVAILABLE, 1);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        accept(SOC, 44);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        source(Status.AVAILABLE, 2);
        accept(SOC, 45);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        EvccApiChannel.acceptRecord(record(SOC, 46, "INT32", true, 2), 3000);
        assertEquals(46, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        source(Status.PENDING, 2);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
    }

    @Test public void forcedReadConfirmsUnchangedValuesButSourceHeartbeatDoesNot() {
        accept(SOC, 43);
        PropertyRecord unchanged = record(SOC, 43, "INT32", true, 1);
        EvccApiChannel.acceptReadBatch(EvccApiChannel.epochForTest(), null,
                List.of(unchanged.requestedSelector), List.of(unchanged), 5000, true);
        assertEquals(43, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        assertEquals(5000, EvccApiChannel.lastUpdatedMs());
        EvccApiChannel.handleSourceState(0, new SourceState(Source.ADAPT_API, Status.AVAILABLE, "", 1, 9000));
        assertEquals(5000, EvccApiChannel.lastUpdatedMs());
    }

    @Test public void missingOrInvalidForcedReadClearsValueWithoutRefreshingItsReceipt() {
        accept(SOC, 43);
        PropertyRecord unavailable = record(SOC, 43, "INT32", false, 1);
        EvccApiChannel.acceptReadBatch(EvccApiChannel.epochForTest(), null,
                List.of(unavailable.requestedSelector), Collections.emptyList(), 5000, true);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        assertEquals(2000, EvccApiChannel.lastUpdatedMs());
        accept(SOC, 43);
        EvccApiChannel.acceptReadBatch(EvccApiChannel.epochForTest(), null,
                List.of(unavailable.requestedSelector), List.of(unavailable), 6000, true);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        assertEquals(2000, EvccApiChannel.lastUpdatedMs());
        accept("CHARGE_FUNC_HV_BATT_CHRG", 609223425);
        accept("CHARGE_FUNC_HV_BATT_CHRG", 609223424);
        assertNull(EvccApiChannel.scalar(BoschBatterySignals.CHARGE_STATE, 1, 9));
    }

    @Test public void delayedReadCannotRestoreAStoppedSession() throws Exception {
        accept(SOC, 43);
        PropertyRecord delayed = record(SOC, 44, "INT32", true, 1);
        long requestEpoch = EvccApiChannel.epochForTest();
        CountDownLatch entered = new CountDownLatch(1), completeRead = new CountDownLatch(1);
        Thread inFlight = new Thread(() -> {
            entered.countDown();
            try { completeRead.await(2, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            EvccApiChannel.acceptReadBatch(requestEpoch, null, List.of(delayed.requestedSelector),
                    List.of(delayed), 5000, true);
        });
        inFlight.start();
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            EvccApiChannel.stop();
        } finally {
            completeRead.countDown();
            inFlight.join(2000);
        }
        assertFalse(inFlight.isAlive());
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        assertEquals(0, EvccApiChannel.lastUpdatedMs());
    }

    @Test public void delayedReadCannotCrossModeOrSourceGeneration() {
        PropertyRecord delayed = record(SOC, 44, "INT32", true, 1);
        long requestEpoch = EvccApiChannel.epochForTest();
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.NATIVE, EvccApiChannel.State.DISABLED);
        EvccApiChannel.acceptReadBatch(requestEpoch, null, List.of(delayed.requestedSelector), List.of(delayed), 5000, true);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        source(Status.AVAILABLE, 2);
        EvccApiChannel.acceptReadBatch(requestEpoch, null, List.of(delayed.requestedSelector), List.of(delayed), 5000, true);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        assertEquals(0, EvccApiChannel.lastUpdatedMs());
        source(Status.UNAVAILABLE, 2);
        PropertyRecord inactive = record(SOC, 45, "INT32", true, 2);
        EvccApiChannel.acceptReadBatch(requestEpoch, null, List.of(inactive.requestedSelector), List.of(inactive), 6000, true);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        assertEquals(0, EvccApiChannel.lastUpdatedMs());
    }

    @Test public void queuedSourceCallbacksCannotRollBackTheKnownGeneration() {
        accept(SOC, 43);
        source(Status.AVAILABLE, 2);
        source(Status.AVAILABLE, 1); // Queued before the generation-2 source query completed.
        accept(SOC, 44);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        EvccApiChannel.acceptRecord(record(SOC, 46, "INT32", true, 2), 3000);
        assertEquals(46, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        source(Status.UNAVAILABLE, 1); // An old disconnect also cannot clear the newer reading.
        assertEquals(46, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 0);
        assertEquals(3000, EvccApiChannel.lastUpdatedMs());
        source(Status.UNAVAILABLE, 2); // A current-generation disconnect still clears immediately.
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
    }
}
