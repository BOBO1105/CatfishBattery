package com.catfish.battery;

import static org.junit.Assert.*;

import com.catfish.battery.EvccApiProtocol.DirectoryPage;
import com.catfish.battery.EvccApiProtocol.PropertyDescriptor;
import com.catfish.battery.EvccApiProtocol.PropertyRecord;
import com.catfish.battery.EvccApiProtocol.PropertySelector;
import com.catfish.battery.EvccApiProtocol.Source;
import com.catfish.battery.EvccApiProtocol.Status;
import com.catfish.battery.EvccApiProtocol.Value;
import com.catfish.battery.EvccApiProtocol.ValueType;

import java.util.Arrays;
import java.util.Collections;
import org.junit.After;
import org.junit.Test;

public class Lynk08CanOdometerTest {
    @After public void reset() {
        EvccApiChannel.resetForTest();
        VehicleProfile.reset();
    }

    private static PropertyDescriptor descriptor(long id, String name, String description, String type) {
        return new PropertyDescriptor(Source.CAN, id, "", Collections.emptyList(), "", name, description, "bus",
                "", 0, "", type, "R", "ON_CHANGE", Collections.emptyList(), null, 1L);
    }

    private static PropertyRecord record(PropertyDescriptor descriptor, PropertySelector requested, String source, Value value) {
        return new PropertyRecord("", requested, source, descriptor, value, Status.OK, "", Collections.emptyList());
    }

    private static DirectoryPage page(String next, String snapshot, PropertyDescriptor... descriptors) {
        java.util.List<PropertyRecord> items = new java.util.ArrayList<>();
        for (PropertyDescriptor d : descriptors) items.add(record(d, null, Source.CAN, null));
        return new DirectoryPage(items, next, snapshot, Status.OK);
    }

    @Test public void boundedDirectoryRequiresOneCandidateAcrossAllTermsAndPages() throws Exception {
        PropertyDescriptor km = descriptor(26, "VehicleOdometerKm", "累计总里程", "Float");
        PropertyDescriptor other = descriptor(27, "TotalVehicleMileage", "车辆总里程 (km)", "Double");
        PropertyDescriptor trip = descriptor(28, "TripOdometer", "行程小计(km)", "Float");
        Lynk08CanOdometer found = Lynk08CanOdometer.discover((q, next, snapshot) ->
                next.isEmpty() ? page("n", "current", trip) : page("", "current", km));
        assertNotNull(found);
        assertEquals(26, found.id);
        assertNull(Lynk08CanOdometer.discover((q, n, t) -> page("", "", km, other)));
        assertNull(Lynk08CanOdometer.discover((q, n, t) -> page(n + "x", "broken-pagination", km)));
        assertNull(Lynk08CanOdometer.discover((q, n, t) ->
                n.isEmpty() ? page("next", "old", km) : page("", "new", km)));
    }

    @Test public void onlyDecodedWholeVehicleDistanceWithSufficientResolutionQualifies() {
        for (String bad : Arrays.asList("行程小计 km", "备份总里程(km)", "range (km)", "odometer km/h",
                "总里程 0.1 km/bit", "总里程 raw (km)", "总里程 0.1 km", "总里程(km) 分辨率1km", "总里程 whole km",
                "total mileage (m), resolution 200 m", "odometer miles", "总里程（厘米）", "odometer", "总里程 m 或 km")) {
            assertNull(bad, Lynk08CanOdometer.match(descriptor(11, "Signal", bad, "Float"), null, ""));
        }
        assertNull(Lynk08CanOdometer.match(descriptor(11, "BkpOfDstTrvld", "总里程 (km)", "Float"), null, ""));
        assertNull(Lynk08CanOdometer.match(descriptor(11, "VehicleOdometerKm", "", "Int32"), null, ""));
        assertNotNull(Lynk08CanOdometer.match(descriptor(11, "VehicleOdometerKm", "resolution 0.1 km", "Float"), null, ""));
        Lynk08CanOdometer m = Lynk08CanOdometer.match(descriptor(11, "Odo", "车辆总里程 (m)", "Int64"), null, "");
        assertNotNull(m);
        assertEquals(1923.4, m.kilometres(1_923_400, ValueType.LONG), .00001);
    }

    @Test public void manualOverrideIsExactAndRequiresCompatiblePhysicalUnits() {
        PropertyDescriptor d = descriptor(31, "MileagePhysical", "", "Float");
        assertNull(Lynk08CanOdometer.match(d, null, ""));
        assertNotNull(Lynk08CanOdometer.match(d, Lynk08CanOdometer.manualSelector("0x1f"), "km"));
        assertNotNull(Lynk08CanOdometer.match(d, Lynk08CanOdometer.manualSelector("MileagePhysical"), "m"));
        assertNull(Lynk08CanOdometer.match(d, Lynk08CanOdometer.manualSelector("MileagePhys"), "km"));
        assertNull(Lynk08CanOdometer.match(d, Lynk08CanOdometer.manualSelector("31"), "ticks"));
        assertNull(Lynk08CanOdometer.match(descriptor(31, "Odometer", "单位 km", "Float"), Lynk08CanOdometer.manualSelector("31"), "m"));
        assertNull(Lynk08CanOdometer.manualSelector("0xZZ"));
    }

    @Test public void manualSelectionKeepsListeningWhileAwaitingAValue() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        EvccApiChannel.configureCanOdometer("VerifiedDistance", "m");
        PropertySelector byName = Lynk08CanOdometer.manualSelector("VerifiedDistance");
        assertTrue(EvccApiChannel.buildSelectors(Collections.emptyList()).contains(byName));
        EvccApiChannel.acceptRecord(new PropertyRecord("", byName, "", null, null, Status.PENDING, "", Collections.emptyList()), 200);
        assertFalse(CarSignals.get(CarSignals.Q.ODOMETER).known());
        PropertyDescriptor known = descriptor(47, "VerifiedDistance", "", "Int32");
        Value m = new Value(ValueType.LONG, "", 51_200L, null, null, "", "", true, Status.AVAILABLE, 201);
        EvccApiChannel.acceptRecord(record(known, byName, Source.CAN, m), 201);
        assertEquals(51.2, CarSignals.get(CarSignals.Q.ODOMETER).v, .00001);
        EvccApiChannel.configureCanOdometer("", "km");
        assertFalse(CarSignals.get(CarSignals.Q.ODOMETER).known());
    }

    @Test public void channelDisplaysFractionalKilometresAndDropsInvalidOrNonCanReadings() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.LYNK_08);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        PropertyDescriptor d = descriptor(20, "VehicleOdometerKm", "", "Float");
        Lynk08CanOdometer target = Lynk08CanOdometer.match(d, null, "");
        EvccApiChannel.replaceCanOdometer(target);
        assertTrue(EvccApiChannel.buildSelectors(Collections.emptyList()).contains(target.selector));
        assertTrue(EvccApiChannel.buildSelectors(Collections.emptyList()).contains(
                new PropertySelector((long) CarSignals.PERF_ODOMETER, "", Source.VHAL, 0, null)));
        Value good = new Value(ValueType.DOUBLE, "", null, 1234.6, null, "", "", true, Status.AVAILABLE, 100);
        EvccApiChannel.acceptRecord(record(d, target.selector, Source.CAN, good), 100);
        assertEquals(1234.6, CarSignals.get(CarSignals.Q.ODOMETER).v, .000001);
        assertTrue(CarSignals.get(CarSignals.Q.ODOMETER).source.contains("CAN"));
        EvccApiChannel.acceptRecord(record(d, target.selector, Source.VHAL, good), 110);
        assertFalse(CarSignals.get(CarSignals.Q.ODOMETER).known());
        Value integer = new Value(ValueType.LONG, "", 1234L, null, null, "", "", true, Status.AVAILABLE, 120);
        EvccApiChannel.acceptRecord(record(d, target.selector, Source.CAN, integer), 120);
        assertFalse(CarSignals.get(CarSignals.Q.ODOMETER).known());
        EvccApiChannel.acceptRecord(record(d, target.selector, Source.CAN, good), 130);
        EvccApiChannel.invalidateSourceValues(Source.CAN);
        assertFalse(CarSignals.get(CarSignals.Q.ODOMETER).known());
    }
}
