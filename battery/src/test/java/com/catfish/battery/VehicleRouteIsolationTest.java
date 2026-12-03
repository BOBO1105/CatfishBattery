package com.catfish.battery;

import static org.junit.Assert.*;
import com.catfish.battery.EvccApiProtocol.*;
import java.util.Collections;
import java.util.List;
import org.junit.After;
import org.junit.Test;

/** Retained cross-route checks for E22H and the existing native vehicle channels. */
public class VehicleRouteIsolationTest {
    @After public void cleanup() {
        EvccApiChannel.resetForTest();
        VehicleProfile.reset();
        VhalStream.floats().clear();
        VhalStream.ints().clear();
        CarSignals.carGear = null;
        CarSignals.carCurrentGear = null;
    }

    private static void select(VehicleProfile.Model model) {
        EvccApiChannel.resetForTest();
        VehicleProfile.reset();
        VehicleProfile.setDetectedModel(model);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        EvccApiChannel.handleSourceState(0, new SourceState(Source.CAPI, Status.AVAILABLE, "", 1, 1000));
    }

    private static PropertyRecord record(String source, int id, String name, int area, String dataType, Value value) {
        PropertySelector selector = new PropertySelector(id & 0xFFFF_FFFFL, "", source, area, null);
        PropertyDescriptor descriptor = new PropertyDescriptor(source, id & 0xFFFF_FFFFL, "", Collections.emptyList(), "", name,
                null, "", "", area, "", dataType, "R", "", Collections.emptyList(), null, 1);
        return new PropertyRecord("", selector, source, descriptor, value, Status.OK, "", Collections.emptyList());
    }

    private static Value number(double number) {
        return new Value(ValueType.DOUBLE, null, null, number, null, null, "", true, Status.AVAILABLE, 1000);
    }

    private static Value bytes(String bytes) {
        return new Value(ValueType.STRING, bytes, null, null, null, bytes, bytes, true, Status.AVAILABLE, 1000);
    }

    @Test public void capabilitiesKeepE22hApiOnlyAndExistingNativeRoutesUnchanged() {
        select(VehicleProfile.Model.XINGYUAN);
        assertEquals(VehicleProfile.Route.E22H, VehicleProfile.route());
        assertTrue(VehicleProfile.usesEvccOnlySignals());
        assertFalse(VehicleProfile.hasNativeGrpcStreams());
        assertFalse(VehicleProfile.hasNativeCanStream());
        assertFalse(VehicleProfile.hasNativeCarPropertyReadings());
        assertTrue(VehicleProfile.hasVerifiedCurrentDirection());
        assertFalse(VehicleProfile.showsCellsView());
        assertFalse(VehicleProfile.usesEnergyDistributionThermalLoads());
        select(VehicleProfile.Model.LYNK_08);
        assertFalse(VehicleProfile.usesEvccOnlySignals());
        assertTrue(VehicleProfile.hasNativeGrpcStreams());
        assertTrue(VehicleProfile.hasNativeCarPropertyReadings());
        assertFalse(VehicleProfile.showsCellsView());
        select(VehicleProfile.Model.GALAXY_E5);
        assertFalse(VehicleProfile.usesEvccOnlySignals());
        assertTrue(VehicleProfile.hasNativeGrpcStreams());
        assertTrue(VehicleProfile.hasNativeCanStream());
        assertTrue(VehicleProfile.showsCellsView());
        select(VehicleProfile.Model.STARSHIP_7);
        assertFalse(VehicleProfile.usesEvccOnlySignals());
        assertTrue(VehicleProfile.usesEnergyDistributionThermalLoads());
    }

    @Test public void wrongManualProfileNeverStartsAnotherVehiclesNativeRoute() {
        for (VehicleProfile.Model selected : new VehicleProfile.Model[]{VehicleProfile.Model.GALAXY_E5,
                VehicleProfile.Model.LYNK_08, VehicleProfile.Model.STARSHIP_7}) {
            select(VehicleProfile.Model.XINGYUAN);
            VehicleProfile.setManual(selected);
            assertEquals(VehicleProfile.Route.UNMATCHED, VehicleProfile.route());
            assertTrue(VehicleProfile.usesEvccOnlySignals());
            assertFalse(VehicleProfile.hasNativeGrpcStreams());
            assertFalse(VehicleProfile.hasNativeCanStream());
            assertFalse(VehicleProfile.hasNativeCarPropertyReadings());
            assertFalse(VehicleProfile.hasVerifiedCurrentDirection());
            assertTrue(EvccApiChannel.buildSelectors(Collections.emptyList()).isEmpty());
        }
    }

    @Test public void e22hCanonicalValuesRemainScopedToCapiWithoutSpeedRescaling() {
        select(VehicleProfile.Model.XINGYUAN);
        EvccApiChannel.acceptRecord(record(Source.APVP, E22hCapiSignals.PROP_SOC,
                "INFO_ID_BMSH_BATTSOC", 0, "Float", number(53)), 2000);
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
        EvccApiChannel.acceptRecord(record(Source.CAPI, E22hCapiSignals.PROP_SOC,
                "INFO_ID_BMSH_BATTSOC", 0, "Float", number(79.3)), 2000);
        assertEquals(79.3, CarSignals.value(CarSignals.Q.SOC_DISPLAY), 1e-6);
        EvccApiChannel.acceptRecord(record(Source.CAPI, E22hCapiSignals.PROP_SPEED,
                "PERF_VEHICLE_SPEED", 0, "Float", number(10)), 2000);
        assertEquals(10, CarSignals.value(CarSignals.Q.SPEED), 0);
    }

    @Test public void selectorAreaAndRawPacketRulesRemainE22hSpecific() {
        select(VehicleProfile.Model.XINGYUAN);
        List<PropertySelector> selectors = EvccApiChannel.buildSelectors(List.of(
                new SourceState(Source.CAPI, Status.AVAILABLE, "", 1, 1000)));
        assertFalse(selectors.isEmpty());
        assertTrue(selectors.stream().allMatch(selector -> Source.CAPI.equals(selector.source)));
        assertTrue(selectors.contains(E22hCapiSignals.byPropId(E22hCapiSignals.PROP_BATT_CURR).selector));
        assertTrue(selectors.contains(E22hCapiSignals.byPropId(E22hCapiSignals.PROP_OBC_CC).fallbackSelector));
        EvccApiChannel.acceptRecord(record(Source.CAPI, E22hCapiSignals.PROP_BATT_CURR, "INFO_ID_BMSH_BATTCURR",
                E22hCapiSignals.AREA_ECARX_BYTES, "Bytes", bytes("[38, 19]")), 2000);
        assertEquals(-9.8, EvccApiChannel.scalar(VehicleBatteryReader.BATT_CURRENT_A, -600, 600), 1e-6);
        EvccApiChannel.acceptRecord(record(Source.CAPI, E22hCapiSignals.PROP_BATT_CURR, "INFO_ID_BMSH_BATTCURR",
                0, "Bytes", bytes("[162, 19]")), 3000);
        assertEquals(-9.8, EvccApiChannel.scalar(VehicleBatteryReader.BATT_CURRENT_A, -600, 600), 1e-6);
    }

    @Test public void readerNeverUsesAnE245CacheOnE22hIncludingWrongManualProfiles() {
        // RANGE_KM is a native VHAL scalar: without the E22H identity guard, a wrong manual
        // selection would expose this old value through both the scalar and range fallback APIs.
        VhalStream.floats().put(VehicleBatteryReader.RANGE_KM, 321f);
        for (VehicleProfile.Model selected : new VehicleProfile.Model[]{null, VehicleProfile.Model.GALAXY_E5,
                VehicleProfile.Model.LYNK_08}) {
            for (EvccApiChannel.Mode mode : EvccApiChannel.Mode.values()) {
                select(VehicleProfile.Model.XINGYUAN);
                VehicleProfile.setManual(selected);
                EvccApiChannel.setModeForTest(mode, EvccApiChannel.State.CONNECTED);
                VehicleBatteryReader reader = new VehicleBatteryReader(null);
                try {
                    assertNull(reader.nativeScalar(VehicleBatteryReader.RANGE_KM, 0, 1500));
                    assertEquals("", reader.nativeScalarSource(VehicleBatteryReader.RANGE_KM, 0, 1500));
                    assertNull(reader.nativeRangeKm());
                    assertEquals("", reader.nativeRangeSource());
                    assertNull(reader.read().rangeKm);
                    assertNull(reader.read().battVoltageV);
                } finally { reader.close(); }
            }
        }
    }
}
