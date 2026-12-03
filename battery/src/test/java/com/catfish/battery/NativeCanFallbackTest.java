package com.catfish.battery;

import static org.junit.Assert.*;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;

/** Synthetic OEM bit patterns only. No private captures or live vehicle connections. */
public class NativeCanFallbackTest {
    @After public void clean() {
        NativeCanFallback.resetForTest(); PackEnergy.clearNative();
        EvccApiChannel.resetForTest(); VehicleProfile.reset();
        VhalStream.floats().clear(); VhalStream.ints().clear();
    }
    private static CanSpiDecoder.Frame frame(int bus, int id, int size, int start, int length, long raw) {
        byte[] bytes = new byte[size];
        for (int i = length - 1, bit = start; i >= 0; i--) {
            if ((raw & (1L << i)) != 0) bytes[bit / 8] |= (byte) (1 << (bit % 8));
            bit = bit % 8 == 0 ? bit + 15 : bit - 1;
        }
        return new CanSpiDecoder.Frame(bus, id, bytes);
    }
    private static CanSpiDecoder.Snapshot sample(long at, CanSpiDecoder.Frame... frames) {
        return new CanSpiDecoder.Snapshot(at, Arrays.asList(frames));
    }
    private static CanSpiDecoder.Snapshot energy(long at) {
        return sample(at, frame(2, 0x286, 8, 4, 13, 600), frame(2, 0x298, 8, 52, 13, 400),
                frame(2, 0x293, 8, 63, 8, 192));
    }

    @Test public void nativeEnergyAndOnlineStatusWorkWithEveryEvccFailureState() {
        for (VehicleProfile.Model model : new VehicleProfile.Model[]{VehicleProfile.Model.GALAXY_E5,
                VehicleProfile.Model.EX5, VehicleProfile.Model.STARSHIP_7, VehicleProfile.Model.LYNK_08_2026,
                VehicleProfile.Model.GALAXY_L6_EMI, VehicleProfile.Model.STARSHIP_7_2025}) {
            for (EvccApiChannel.State state : new EvccApiChannel.State[]{EvccApiChannel.State.NOT_INSTALLED,
                    EvccApiChannel.State.UNAUTHORIZED, EvccApiChannel.State.SERVICE_DISABLED}) {
                clean(); VehicleProfile.setDetectedModel(model);
                EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, state);
                long now = System.currentTimeMillis();
                NativeCanFallback.sampleForTest(energy(now), now);
                assertTrue(model.name(), EvccApiChannel.statusSnapshot().nativeCanFresh);
                assertEquals(12000, PackEnergy.latest().leftWh, 0);
                assertEquals(20000, PackEnergy.latest().usableWh(), 0);
                assertEquals(96, SohRecorder.fetchEgyCdn(), 0);
                assertEquals(12000, CarSignals.value(CarSignals.Q.ENERGY_LEFT), 0);
                EvccApiChannel.setModeForTest(EvccApiChannel.Mode.NATIVE, EvccApiChannel.State.DISABLED);
                assertEquals(12000, PackEnergy.latest().leftWh, 0);
            }
        }
    }

    @Test public void e245MissingEnergyDoesNotHideOtherNativeReadingsAndNeverRetainsOldEnergy() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        long now = System.currentTimeMillis() - 100;
        NativeCanFallback.sampleForTest(energy(now), now);
        NativeCanFallback.sampleForTest(sample(now + 1, frame(2, 0x293, 8, 63, 8, 192)), now + 1);
        assertTrue(EvccApiChannel.statusSnapshot().nativeCanFresh);
        assertEquals(96, NativeCanFallback.scalar(EvccApiChannel.CAN_SOH_PCT, 0, 100), 0);
        assertNull(PackEnergy.nativeLatest());
        NativeCanFallback.sampleForTest(null, now + 2);
        assertFalse(EvccApiChannel.statusSnapshot().nativeCanFresh);
        assertNull(NativeCanFallback.scalar(EvccApiChannel.CAN_SOH_PCT, 0, 100));
    }

    @Test public void retainedReplayedFutureAndDisconnectedSnapshotsCannotReviveNativeCaches() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        long now = System.currentTimeMillis() - 20;
        CanSpiDecoder.Snapshot s = energy(now);
        NativeCanFallback.sampleForTest(s, now);
        assertNotNull(PackEnergy.nativeLatest());
        NativeCanFallback.sampleForTest(s, now + 1);
        assertNull(PackEnergy.nativeLatest());
        assertFalse(EvccApiChannel.statusSnapshot().nativeCanFresh);
        NativeCanFallback.sampleForTest(energy(now + 2), now + NativeCanSignals.FRESH_MS + 3);
        assertNull(PackEnergy.nativeLatest());
        NativeCanFallback.sampleForTest(energy(now + 5000), now);
        assertNull(PackEnergy.nativeLatest());
        NativeCanFallback.sampleForTest(energy(now + 3), now + 3);
        assertNotNull(PackEnergy.nativeLatest());
        NativeCanFallback.resetForTest();
        assertNull(PackEnergy.nativeLatest());
        assertTrue(Double.isNaN(PackEnergy.odometerHiResKm(now)));
        assertFalse(new PackEnergy.Reading(1, 2, 96, now + 1000).fresh(now));
    }

    @Test public void e245OdometerVariantsKeepTheirOriginalPriorityAndExpire() {
        long now = System.currentTimeMillis();
        for (VehicleProfile.Model model : new VehicleProfile.Model[]{VehicleProfile.Model.GALAXY_E5,
                VehicleProfile.Model.STARSHIP_7, VehicleProfile.Model.LYNK_08_2026}) {
            clean(); VehicleProfile.setDetectedModel(model);
            CanSpiDecoder.Frame e245 = frame(1, 0x103, 64, 136, 25, 123456);
            CanSpiDecoder.Frame hybrid = frame(1, 0x3f, 64, 135, 25, 234567);
            CanSpiDecoder.Frame backup = frame(3, 0x3c0, 64, 79, 25, 345678);
            NativeCanFallback.sampleForTest(sample(now, e245, hybrid, backup), now);
            assertEquals(model == VehicleProfile.Model.GALAXY_E5 ? 12345.6 : 23456.7,
                    PackEnergy.odometerHiResKm(now), .00001);
            NativeCanFallback.sampleForTest(sample(now + 1, backup), now + 1);
            assertEquals(34567.8, PackEnergy.odometerHiResKm(now + 1), .00001);
            assertTrue(Double.isNaN(PackEnergy.odometerHiResKm(now + 1 + NativeCanSignals.FRESH_MS + 1)));
        }
    }

    @Test public void p145ReadsItsVerifiedFuelAndClimateSignalsWithoutInventingMissingMotorPower() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7_2025);
        long now = System.currentTimeMillis();
        byte[] f171 = new byte[64];
        // AcEgyDistbn = 20 * 20 = 400 W (start 7, len 10); ThmEgyDistbn = 0 W (start 217, len 10); HvConvPwrAct = 22 * 20 = 440 W (start 73, len 10)
        putMotorola(f171, 7, 10, 20);
        putMotorola(f171, 73, 10, 22);
        putMotorola(f171, 217, 10, 0);
        NativeCanFallback.sampleForTest(sample(now, frame(1, 0x1c3, 64, 10, 11, 210),
                frame(2, 0x341, 8, 2, 11, 0), frame(1, 0x22e, 64, 71, 8, 75),
                frame(1, 0x3f, 64, 65, 10, 150), frame(1, 0x210, 64, 185, 10, 0),
                new CanSpiDecoder.Frame(1, 0x171, f171),
                frame(1, 0x482, 64, 447, 11, 1300), frame(1, 0x489, 64, 247, 14, 8188)), now);
        assertEquals(210, NativeCanFallback.scalar(CapiHybridSignals.CLIMATE_POWER_W, 0, 2046), 0);
        assertEquals(400, NativeCanFallback.scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 0, 20440), 0);
        assertEquals(0, NativeCanFallback.scalar(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W, 0, 20440), 0);
        assertEquals(440, NativeCanFallback.scalar(VehicleBatteryReader.DCDC_W, 0, 10000), 0);
        assertNull(NativeCanFallback.scalar(VehicleBatteryReader.CABIN_THERM_W, 0, 40000));
        assertNull(NativeCanFallback.scalar(VehicleBatteryReader.BATT_THERM_W, 0, 40000));
        assertEquals(75, NativeCanFallback.scalar(VehicleBatteryReader.FUEL_PERCENT, 0, 100), 0);
        assertEquals(30, NativeCanFallback.scalar(CapiHybridSignals.FUEL_LITERS, 0, 200), 0);
        assertNull(NativeCanFallback.scalar(ApvpBatteryStream.WHL_MOT_V, 0, 1000));
        assertNull(NativeCanFallback.scalar(ApvpBatteryStream.WHL_MOT_A, -1000, 1000));
        assertTrue(Double.isNaN(SchematicReadings.motorPower(0, Double.NaN)));
        // All-ones raw 1023 (20460 W) on AcEgyDistbn / ThmEgyDistbn is rejected as invalid.
        byte[] invalid171 = new byte[64];
        putMotorola(invalid171, 7, 10, 1023);
        putMotorola(invalid171, 217, 10, 1023);
        NativeCanFallback.sampleForTest(sample(now + 1, new CanSpiDecoder.Frame(1, 0x171, invalid171)), now + 1);
        assertNull(NativeCanFallback.scalar(VehicleBatteryReader.CABIN_EGY_DISTBN_W, 0, 20440));
        assertNull(NativeCanFallback.scalar(VehicleBatteryReader.BATT_THM_EGY_DISTBN_W, 0, 20440));
    }

    private static void putMotorola(byte[] bytes, int start, int length, long raw) {
        for (int i = length - 1, bit = start; i >= 0; i--) {
            if ((raw & (1L << i)) != 0) bytes[bit / 8] |= (byte) (1 << (bit % 8));
            bit = bit % 8 == 0 ? bit + 15 : bit - 1;
        }
    }

    @Test public void sameRouteModelChangesRequireNewDecodersAndRejectPreviousOwner() {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_E5);
        long now = System.currentTimeMillis();
        NativeCanFallback.sampleForTest(energy(now), now);
        assertTrue(BatteryDataHub.needsChannelRestart(VehicleProfile.Route.E245, VehicleProfile.Model.STARSHIP_7_2025));
        assertFalse(BatteryDataHub.needsChannelRestart(VehicleProfile.Route.E245, VehicleProfile.Model.GALAXY_E5));
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7);
        assertNull(PackEnergy.nativeLatest());
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7_2025);
        assertEquals(0, NativeCanFallback.lastUpdatedMs());
        assertNull(PackEnergy.nativeLatest());
        assertNull(NativeCanFallback.scalar(EvccApiChannel.CAN_SOH_PCT, 0, 100));
    }

    @Test public void p145ConnectsIndependentlyOnlyOnAuditedFirmwareAndCloseDropsLateResults() throws Exception {
        VehicleProfile.setDetectedModel(VehicleProfile.Model.STARSHIP_7_2025);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.UNAUTHORIZED);
        assertTrue(P145CanSignals.supportsFirmware("IHU039G", P145CanSignals.BUILD_ID));
        assertFalse(P145CanSignals.supportsFirmware("IHU040G", P145CanSignals.BUILD_ID));
        try (NativeCanFallback ignored = new NativeCanFallback("IHU039G", "future", () -> { fail(); return null; })) {
            assertEquals("CAN firmware not verified", NativeCanFallback.reason());
        }
        CountDownLatch entered = new CountDownLatch(1), finish = new CountDownLatch(1), exited = new CountDownLatch(1);
        NativeCanFallback owner = new NativeCanFallback("IHU039G", P145CanSignals.BUILD_ID, () -> {
            entered.countDown();
            try { finish.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            exited.countDown(); return energy(System.currentTimeMillis());
        });
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        owner.close(); finish.countDown(); assertTrue(exited.await(2, TimeUnit.SECONDS));
        assertNull(PackEnergy.nativeLatest());
        assertEquals(0, NativeCanFallback.lastUpdatedMs());
    }
}
