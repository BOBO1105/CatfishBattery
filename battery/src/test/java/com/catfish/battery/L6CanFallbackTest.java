package com.catfish.battery;

import static com.catfish.battery.EvccApiProtocol.*;
import static org.junit.Assert.*;

import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Synthetic bit patterns with independently specified OEM positions; no private vehicle captures in git. */
public class L6CanFallbackTest {
    @Before public void setup() {
        clean();
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_L6_EMI);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
    }
    @After public void clean() {
        NativeCanFallback.resetForTest();
        EvccApiChannel.resetForTest();
        VehicleProfile.reset();
        PackEnergy.setLatest(null);
        CarSignals.carCurrentGear = null;
        CarSignals.carGear = null;
        VhalStream.floats().clear();
        VhalStream.ints().clear();
        I18n.setZh(false);
    }

    private static byte[] bits(int bytes, int start, int length, long value) {
        byte[] data = new byte[bytes];
        for (int i = length - 1, bit = start; i >= 0; i--) {
            if ((value & (1L << i)) != 0) data[bit / 8] |= (byte) (1 << (bit % 8));
            bit = bit % 8 == 0 ? bit + 15 : bit - 1;
        }
        return data;
    }
    private static CanSpiDecoder.Frame frame(int bus, int id, int bytes, int start, int length, long raw) {
        return new CanSpiDecoder.Frame(bus, id, bits(bytes, start, length, raw));
    }
    private static CanSpiDecoder.Snapshot snapshot(long at, CanSpiDecoder.Frame... frames) {
        return new CanSpiDecoder.Snapshot(at, java.util.Arrays.asList(frames));
    }
    private static NativeCanSignals.Cache cache(long at, CanSpiDecoder.Frame... frames) {
        NativeCanSignals.Cache c = new NativeCanSignals.Cache(L6CanSignals.ENTRIES);
        assertTrue(c.accept(snapshot(at, frames), at)); return c;
    }

    @Test public void climateSignalsKeepTheirOwnUnitsAndNeverMasqueradeAsCompleteThermalLoads() {
        long now = System.currentTimeMillis();
        NativeCanSignals.Cache c = cache(now, frame(1, 0x1c3, 64, 10, 11, 185), frame(2, 0x341, 8, 2, 11, 12));
        assertEquals(185, c.reading(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046, now).value, 0);
        assertEquals(1200, c.reading(CapiHybridSignals.BATTERY_CLIMATE_POWER_W, 0, 204600, now).value, 0);
        assertTrue(c.reading(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046, now).source.contains("bus1 0x1c3 ClimaPwrCns"));
        assertNull(c.reading(VehicleBatteryReader.CABIN_THERM_W, 0, 40000, now));
        assertNull(c.reading(VehicleBatteryReader.BATT_THERM_W, 0, 40000, now));
        assertNull(c.reading(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 0, 20440, now));
        assertNull(c.reading(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W, 0, 20440, now));
        assertNull(c.reading(ApvpBatteryStream.WHL_MOT_V, 0, 1000, now));
        assertNull(c.reading(ApvpBatteryStream.WHL_MOT_A, -1000, 1000, now));
    }

    @Test public void bus1Frames482And489DecodeElecMot2AndRejectAllOnesSentinel() {
        long now = System.currentTimeMillis();
        // ElecMot2UDc: raw 1333 * 0.25 = 333.25 V; ElecMot2IDc: raw 8109 * 0.1 - 818.8 = -7.9 A (parked engine gen).
        NativeCanSignals.Cache c = cache(now,
                frame(1, 0x482, 64, 447, 11, 1333),
                frame(1, 0x489, 64, 247, 14, 8109));
        NativeCanSignals.Reading v = c.reading(ApvpBatteryStream.WHL_MOT_V, 0, 1000, now);
        NativeCanSignals.Reading a = c.reading(ApvpBatteryStream.WHL_MOT_A, -1000, 1000, now);
        assertNotNull(v);
        assertNotNull(a);
        assertEquals(333.25, v.value, 1e-6);
        assertEquals(-7.9, a.value, 1e-6);
        assertTrue(v.source.contains("bus1 0x482 ElecMot2UDc"));
        assertTrue(a.source.contains("bus1 0x489 ElecMot2IDc"));
        // All-ones sentinels (0x7ff = 511.75 V, 0x3fff = +819.5 A) are rejected.
        assertFalse(c.accept(snapshot(now + 1,
                frame(1, 0x482, 64, 447, 11, 0x7FF),
                frame(1, 0x489, 64, 247, 14, 0x3FFF)), now + 1));
    }

    @Test public void bus1Frame171DecodesAcEgyDistbnAndThmEgyDistbnAndRejectsAllOnesSentinel() {
        long now = System.currentTimeMillis();
        byte[] data = new byte[64];
        // AcEgyDistbn = 9 * 20 = 180 W, HvConvPwrAct = 14 * 20 = 280 W, ThmEgyDistbn = 15 * 20 = 300 W
        putBits(data, 7, 10, 9);
        putBits(data, 73, 10, 14);
        putBits(data, 217, 10, 15);
        NativeCanSignals.Cache c = cache(now, new CanSpiDecoder.Frame(1, 0x171, data));
        NativeCanSignals.Reading ac = c.reading(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 0, 20440, now);
        NativeCanSignals.Reading thm = c.reading(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W, 0, 20440, now);
        assertNotNull(ac);
        assertNotNull(thm);
        assertEquals(180, ac.value, 0);
        assertEquals(300, thm.value, 0);
        assertEquals(280, c.reading(VehicleBatteryReader.DCDC_W, 0, 10000, now).value, 0);
        assertTrue(ac.source.contains("bus1 0x171 AcEgyDistbn"));
        assertTrue(thm.source.contains("bus1 0x171 ThmEgyDistbn"));
        // Raw 1023 (20460 W) clears AcEgyDistbn / ThmEgyDistbn without dropping valid HvConvPwrAct in the same frame.
        byte[] invalid = new byte[64];
        putBits(invalid, 7, 10, 1023);
        putBits(invalid, 73, 10, 14);
        putBits(invalid, 217, 10, 1023);
        assertTrue(c.accept(snapshot(now + 1, new CanSpiDecoder.Frame(1, 0x171, invalid)), now + 1));
        assertEquals(280, c.reading(VehicleBatteryReader.DCDC_W, 0, 10000, now + 1).value, 0);
        assertNull(c.reading(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 0, 20440, now + 1));
        assertNull(c.reading(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W, 0, 20440, now + 1));
        putBits(invalid, 73, 10, 1023);
        assertFalse(c.accept(snapshot(now + 2, new CanSpiDecoder.Frame(1, 0x171, invalid)), now + 2));
        assertFalse(c.accept(snapshot(now + 3, new CanSpiDecoder.Frame(2, 0x171, data)), now + 3));
    }

    private static void putBits(byte[] data, int start, int length, long value) {
        for (int i = length - 1, bit = start; i >= 0; i--) {
            if ((value & (1L << i)) != 0) data[bit / 8] |= (byte) (1 << (bit % 8));
            bit = bit % 8 == 0 ? bit + 15 : bit - 1;
        }
    }

    @Test public void zeroIsAvailableButAllOnesWrongBusAndTruncationAreNot() {
        long now = System.currentTimeMillis();
        NativeCanSignals.Cache c = cache(now, frame(2, 0x341, 8, 2, 11, 0));
        assertEquals(0, c.reading(CapiHybridSignals.BATTERY_CLIMATE_POWER_W, 0, 204600, now).value, 0);
        assertFalse(c.accept(snapshot(now + 1, frame(2, 0x341, 8, 2, 11, 2047)), now + 1));
        assertNull(c.reading(CapiHybridSignals.BATTERY_CLIMATE_POWER_W, 0, 204600, now + 1));
        assertFalse(c.accept(snapshot(now + 2, frame(0, 0x1c3, 64, 10, 11, 185)), now + 2));
        assertFalse(c.accept(snapshot(now + 3, new CanSpiDecoder.Frame(1, 0x1c3, new byte[1])), now + 3));
    }

    @Test public void replacementExpiryDisconnectReplayAndOldPacketsRemoveValues() {
        long now = System.currentTimeMillis();
        CanSpiDecoder.Frame f = frame(1, 0x1c3, 64, 10, 11, 185);
        NativeCanSignals.Cache c = cache(now, f);
        assertNull(c.reading(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046, now + NativeCanSignals.FRESH_MS + 1));
        assertFalse(c.accept(snapshot(now, f), now + 1));
        assertNull(c.reading(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046, now + 1));
        assertTrue(c.accept(snapshot(now + 2, f), now + 2));
        assertFalse(c.accept(snapshot(now + 3), now + 3));
        assertNull(c.reading(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046, now + 3));
        assertFalse(c.accept(snapshot(now + 4, f), now + 40_000));
        assertTrue(c.accept(snapshot(now + 40_001, f), now + 40_001));
        assertFalse(c.accept(null, now + 40_002));
        // A retained packet must not get another full lifetime just because a new subscriber received it.
        NativeCanSignals.Cache delayed = new NativeCanSignals.Cache(L6CanSignals.ENTRIES);
        assertFalse(delayed.accept(snapshot(now - 10_000, f), now));
        assertTrue(delayed.accept(snapshot(now - 3000, f), now));
        assertNull(delayed.reading(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046, now + 501));
        assertFalse(delayed.accept(snapshot(now + 2000, f), now));
    }

    @Test public void gearAndSpeedAreCanonicalAndMovingParkIsRejected() {
        long now = System.currentTimeMillis() - 100;
        // Current approved DBC: PropulsionCAN 0x4B gear, PrivateInfoCAN 0x20 speed.
        NativeCanSignals.Entry speed = L6CanSignals.ENTRIES.get(ApvpBatteryStream.SPEED_MS);
        assertEquals("m/s", speed.signal.unit);
        NativeCanFallback.sampleForTest(snapshot(now, frame(2, 0x4b, 8, 27, 3, 0)), now);
        assertEquals(4, CarSignals.value(CarSignals.Q.GEAR), 0);
        for (int raw = 1; raw <= 4; raw++) {
            long t = now + raw;
            NativeCanFallback.sampleForTest(snapshot(t, frame(2, 0x4b, 8, 27, 3, raw)), t);
            assertEquals(new int[]{4, 2, 1, 8, 8}[raw], CarSignals.value(CarSignals.Q.GEAR), 0);
        }
        NativeCanFallback.sampleForTest(snapshot(now + 5, frame(2, 0x4b, 8, 27, 3, 0),
                frame(4, 0x20, 8, 38, 15, 2560)), now + 5);
        assertEquals(2560 * .00391 * 3.6, CarSignals.value(CarSignals.Q.SPEED), .000001);
        assertFalse(CarSignals.parked(CarSignals.value(CarSignals.Q.GEAR)));
    }

    @Test public void nativeFallbackWorksWithoutEvccAndNeverLeaksToAnotherModel() {
        long now = System.currentTimeMillis();
        NativeCanFallback.sampleForTest(snapshot(now, frame(1, 0x1c3, 64, 10, 11, 185)), now);
        assertEquals(185, NativeCanFallback.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046), 0);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.NATIVE, EvccApiChannel.State.DISABLED);
        assertEquals(185, NativeCanFallback.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046), 0);
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        assertNull(NativeCanFallback.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046));
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7_2025);
        assertNull(NativeCanFallback.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046));
    }

    @Test public void evccNewSignalsUseExactSourceReferencesAndRejectWrongDescriptors() {
        long now = System.currentTimeMillis();
        String reference = CapiHybridSignals.CAN_REFERENCES.get("ClimaPwrCns");
        PropertySelector sel = new PropertySelector(null, reference, Source.CAN, 0, null);
        PropertyDescriptor d = new PropertyDescriptor(Source.CAN, 1942771609, "", Collections.singletonList(reference), "",
                "ClimaPwrCns", "", "", "", 0, "", "Int64", "R", "", Collections.emptyList(), null, 1);
        Value v = new Value(ValueType.STRING, "185", null, null, null, "185", "185", true, Status.AVAILABLE, now);
        EvccApiChannel.acceptRecord(new PropertyRecord("", sel, Source.CAN, d, v, Status.OK, "", Collections.emptyList()), now);
        assertEquals(185, EvccApiChannel.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046), 0);
        assertNull(EvccApiChannel.scalar(VehicleBatteryReader.CABIN_THERM_W, 0, 40000));
        assertEquals(reference, CapiHybridSignals.P145_CAN_REFERENCES.get("ClimaPwrCns"));
        EvccApiChannel.resetForTest();
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        PropertyDescriptor wrong = new PropertyDescriptor(Source.CAN, 1942771609, "", Collections.singletonList(reference), "",
                "DifferentSignal", "", "", "", 0, "", "Int64", "R", "", Collections.emptyList(), null, 1);
        EvccApiChannel.acceptRecord(new PropertyRecord("", sel, Source.CAN, wrong, v, Status.OK, "", Collections.emptyList()), now);
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046));
        Value invalid = new Value(ValueType.STRING, "2047", null, null, null, "2047", "2047", true, Status.AVAILABLE, now);
        EvccApiChannel.acceptRecord(new PropertyRecord("", sel, Source.CAN, d, invalid, Status.OK, "", Collections.emptyList()), now);
        assertNull(EvccApiChannel.scalar(CapiHybridSignals.CLIMATE_POWER_W, -1e9, 1e9));
    }

    @Test public void evccRemainsFirstAndOtherPropertiesFallBackIndependently() {
        long now = System.currentTimeMillis();
        NativeCanFallback.sampleForTest(snapshot(now, frame(2, 0x131, 8, 39, 10, 800),
                frame(2, 0x286, 8, 4, 13, 400)), now);
        String name = "DispHvBattLvlOfChrg", reference = CapiHybridSignals.CAN_REFERENCES.get(name);
        PropertySelector sel = new PropertySelector(null, reference, Source.CAN, 0, null);
        PropertyDescriptor d = new PropertyDescriptor(Source.CAN, 1, "", Collections.singletonList(reference), "",
                name, "", "", "", 0, "", "FLOAT", "R", "", Collections.emptyList(), null, 1);
        Value v = new Value(ValueType.STRING, "79", null, null, null, "79", "79", true, Status.AVAILABLE, now);
        EvccApiChannel.acceptRecord(new PropertyRecord("", sel, Source.CAN, d, v, Status.OK, "", Collections.emptyList()), now);
        assertEquals(79, CarSignals.value(CarSignals.Q.SOC_DISPLAY), .000001);
        assertTrue(CarSignals.get(CarSignals.Q.SOC_DISPLAY).source.startsWith("EVCC"));
        assertEquals(8000, CarSignals.value(CarSignals.Q.ENERGY_LEFT), 0);
        assertTrue(CarSignals.get(CarSignals.Q.ENERGY_LEFT).source.startsWith("CAN bus2"));
        Value pending = new Value(ValueType.STRING, "79", null, null, null, "79", "79", false, Status.PENDING, now);
        EvccApiChannel.acceptRecord(new PropertyRecord("", sel, Source.CAN, d, pending, Status.OK, "", Collections.emptyList()), now);
        assertEquals(80, CarSignals.value(CarSignals.Q.SOC_DISPLAY), .000001);
        NativeCanFallback.resetForTest();
        assertFalse(CarSignals.get(CarSignals.Q.SOC_DISPLAY).known());
    }

    @Test public void energyNeedsTheSameFreshSnapshotAndNeverCombinesPartialPolls() {
        long now = System.currentTimeMillis() - 100;
        CanSpiDecoder.Frame left = frame(2, 0x286, 8, 4, 13, 400), room = frame(2, 0x298, 8, 52, 13, 500);
        NativeCanFallback.sampleForTest(snapshot(now, left, room), now);
        assertEquals(18000, NativeCanFallback.energy(now).usableWh(), 0);
        assertNotNull(PackEnergy.nativeLatest());
        assertNull(NativeCanFallback.energy(now + NativeCanSignals.FRESH_MS + 1));
        NativeCanFallback.sampleForTest(snapshot(now + 1, left), now + 1);
        assertNull(NativeCanFallback.energy(now + 1));
        NativeCanFallback.sampleForTest(snapshot(now + 2, room), now + 2);
        assertNull(NativeCanFallback.energy(now + 2));
        assertNull(PackEnergy.decode(snapshot(now, left, room), now)); // legacy decoder stays off on L6
    }

    @Test public void dataSheetShowsNamedReadingsWithoutChangingTheThermalBreakdown() throws Exception {
        org.json.JSONObject data = new org.json.JSONObject()
                .put("flow", new org.json.JSONObject().put("climatePowerW", 185).put("batteryClimatePowerW", 0))
                .put("telemetrySources", new org.json.JSONObject().put("climatePowerW", "CAN bus1 0x1c3 ClimaPwrCns"));
        boolean sawClimate = false, sawBattery = false;
        for (DataSheet.Row row : DataSheet.rows(data, false)) {
            if (row.item.equals("Climate power signal")) {
                sawClimate = true;
                assertEquals("185 W", row.value);
                assertTrue(row.source.contains("ClimaPwrCns"));
                assertTrue(row.how.contains("not verified as total"));
            }
            if (row.item.equals("Battery climate power signal")) { sawBattery = true; assertEquals("0 W", row.value); }
            if (row.item.equals("Cabin climate") || row.item.equals("Battery thermal")) assertEquals(UiFormat.MISSING, row.value);
        }
        assertTrue(sawClimate && sawBattery);
        for (DataSheet.Row row : DataSheet.rows(new org.json.JSONObject(), false))
            assertFalse(row.item.equals("Climate power signal") || row.item.equals("Battery climate power signal"));
    }

    @Test public void unverifiedFirmwareNeverStartsTransportAndLateCloseCannotRestoreCache() throws Exception {
        assertTrue(L6CanSignals.supportsFirmware("IHU040G", L6CanSignals.BUILD_ID));
        assertFalse(L6CanSignals.supportsFirmware("IHU040G", "future-build"));
        assertFalse(L6CanSignals.supportsFirmware("IHU039G", L6CanSignals.BUILD_ID));
        try (NativeCanFallback ignored = new NativeCanFallback("IHU040G", "future-build", () -> { fail("must not connect"); return null; })) {
            assertEquals("CAN firmware not verified", NativeCanFallback.reason());
        }
        CountDownLatch entered = new CountDownLatch(1), complete = new CountDownLatch(1), exited = new CountDownLatch(1);
        NativeCanFallback fallback = new NativeCanFallback("IHU040G", L6CanSignals.BUILD_ID, () -> {
            entered.countDown();
            try { complete.await(2, TimeUnit.SECONDS); } catch (InterruptedException expected) { }
            long now = System.currentTimeMillis();
            exited.countDown(); return snapshot(now, frame(1, 0x1c3, 64, 10, 11, 185));
        });
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        fallback.close(); complete.countDown();
        assertTrue(exited.await(2, TimeUnit.SECONDS));
        assertNull(NativeCanFallback.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046));
    }
}
