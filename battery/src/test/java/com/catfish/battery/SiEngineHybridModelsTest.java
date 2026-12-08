package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.catfish.battery.EvccApiProtocol.PropertyDescriptor;
import com.catfish.battery.EvccApiProtocol.PropertyRecord;
import com.catfish.battery.EvccApiProtocol.PropertySelector;
import com.catfish.battery.EvccApiProtocol.Source;
import com.catfish.battery.EvccApiProtocol.Status;
import com.catfish.battery.EvccApiProtocol.Value;
import com.catfish.battery.EvccApiProtocol.ValueType;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

/**
 * Real-car diagnostic verification tests for SiEngine SE1000 PHEVs:
 * - Lynk & Co 07 EM-P (se1000_ds11_slave / se1000_ds11_slave_car)
 * - Galaxy Xingyao 8 (se1000_p171_slave / se1000_p171_slave_car)
 */
public class SiEngineHybridModelsTest {

    @Before public void resetBefore() {
        VehicleProfile.reset();
        EvccApiChannel.resetForTest();
    }

    @After public void resetAfter() {
        VehicleProfile.reset();
        EvccApiChannel.resetForTest();
    }

    @Test public void identifiesDs11Lynk07AndP171Xingyao8FromModelAndProduct() {
        VehicleProfile.Identification ds11 = VehicleProfile.identify("se1000_ds11_slave", "se1000_ds11_slave_car", "SiEngine");
        assertSame(VehicleProfile.Model.LYNK_07, ds11.model);
        assertEquals("Build.MODEL", ds11.source);
        assertSame(VehicleProfile.Model.LYNK_07, VehicleProfile.detectModel("", "se1000_ds11_slave_car", null));
        assertSame(VehicleProfile.Model.LYNK_07, VehicleProfile.detectModel("ds11", "", null));
        assertSame(VehiclePlatform.LYNK_07, VehiclePlatform.of("se1000_ds11_slave_car"));
        assertEquals("领克 07", VehicleProfile.Model.LYNK_07.zh);
        assertEquals("Lynk & Co 07", VehicleProfile.Model.LYNK_07.en);

        VehicleProfile.Identification p171 = VehicleProfile.identify("se1000_p171_slave", "se1000_p171_slave_car", "SiEngine");
        assertSame(VehicleProfile.Model.GALAXY_XINGYAO_8, p171.model);
        assertEquals("Build.MODEL", p171.source);
        assertSame(VehicleProfile.Model.GALAXY_XINGYAO_8, VehicleProfile.detectModel("", "se1000_p171_slave_car", null));
        assertSame(VehicleProfile.Model.GALAXY_XINGYAO_8, VehicleProfile.detectModel("p171", "", null));
        assertSame(VehiclePlatform.GALAXY_XINGYAO_8, VehiclePlatform.of("se1000_p171_slave_car"));
        assertEquals("银河星耀 8", VehicleProfile.Model.GALAXY_XINGYAO_8.zh);
        assertEquals("Galaxy Xingyao 8", VehicleProfile.Model.GALAXY_XINGYAO_8.en);

        // Routing & cross-override safety
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.routeFor(VehicleProfile.Model.LYNK_07, null));
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.routeFor(VehicleProfile.Model.GALAXY_XINGYAO_8, null));
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.routeFor(VehicleProfile.Model.GENERIC, VehicleProfile.Model.LYNK_07));
        assertSame(VehicleProfile.Route.DX11, VehicleProfile.routeFor(VehicleProfile.Model.GENERIC, VehicleProfile.Model.GALAXY_XINGYAO_8));
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.routeFor(VehicleProfile.Model.LYNK_07, VehicleProfile.Model.EX5));
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.routeFor(VehicleProfile.Model.GALAXY_XINGYAO_8, VehicleProfile.Model.LYNK_08));
        assertSame(VehicleProfile.Route.UNMATCHED, VehicleProfile.routeFor(VehicleProfile.Model.LYNK_08_2026, VehicleProfile.Model.LYNK_07));
    }

    @Test public void ds11AndP171CapabilitiesApvpTablesAndEvccSelectors() {
        for (VehicleProfile.Model model : new VehicleProfile.Model[] {
                VehicleProfile.Model.LYNK_07, VehicleProfile.Model.GALAXY_XINGYAO_8 }) {
            VehicleProfile.reset();
            VehicleProfile.setDetectedModel(model);
            assertTrue(VehicleProfile.usesLynk08Signals());
            assertTrue(VehicleProfile.hasCombustionEngine());
            assertTrue(VehicleProfile.usesApvpTireTemps());
            assertTrue(VehicleProfile.usesApvpChargeTargetFeedback());
            assertTrue(VehicleProfile.usesNewSiEngineClusterSoc());
            assertFalse(VehicleProfile.usesDirectRatedRangeSignal());
            assertFalse(VehicleProfile.usesWhlMotSingleMotor());
            assertEquals(model == VehicleProfile.Model.LYNK_07
                            ? "ds11_cn_apvp_signal_config.json" : "p171_cn_apvp_signal_config.json",
                    VehicleProfile.dx11ApvpTableName());

            List<PropertySelector> sels = EvccApiChannel.buildSelectors(Collections.emptyList());
            // Keeps PHEV signals
            assertTrue(sels.contains(new PropertySelector((long) Lynk08Vhal.FUEL_PERCENT_ID, "", Source.VHAL, 0, null)));
            assertTrue(sels.contains(new PropertySelector((long) Lynk08Vhal.COMBINED_RANGE_ID, "", Source.VHAL, 0, null)));
            assertTrue(sels.contains(new PropertySelector(null, "EngNSafeEngN", Source.APVP, 0, null)));
            assertTrue(sels.contains(new PropertySelector(null, "IsgIDc", Source.APVP, 0, null)));
            // Uses newer SiEngine signals (APVP tire temps, BookChrgnTarValFb, VHAL 559972446)
            assertTrue(sels.contains(new PropertySelector((long) Lynk08Vhal.Z20_CLUSTER_PERCENT, "", Source.VHAL, 0, null)));
            assertTrue(sels.contains(new PropertySelector(null, "BookChrgnTarValFb", Source.APVP, 0, null)));
            assertTrue(sels.contains(new PropertySelector(null, "LeFrntTireMsgT", Source.APVP, 0, null)));
            // Excludes buggy/absent VHAL tire temps, old DX11 VHAL charge target, and Z20-only range targets
            assertFalse(sels.contains(new PropertySelector((long) Lynk08Vhal.TIRE_TEMP_ID, "", Source.VHAL, 1, null)));
            assertFalse(sels.contains(new PropertySelector((long) Lynk08Vhal.CHARGE_TARGET_SOC, "", Source.VHAL, 0, null)));
            assertFalse(sels.contains(new PropertySelector((long) Lynk08Vhal.CHARGING_RANGE_ID, "", Source.VHAL, 0, null)));
            assertFalse(sels.contains(new PropertySelector(null, "DstEstimdToEmptyForTarSoc1", Source.APVP, 0, null)));
        }
    }

    @Test public void p171KpaTirePressureNormalizesToBarAndDs11BarPassesThrough() {
        // Direct Lynk08Vhal cache test
        Lynk08Vhal cache = new Lynk08Vhal();
        cache.update(Lynk08Vhal.TIRE_PRESSURE_ID, 1, 254.0, true); // P171 kPa
        cache.update(Lynk08Vhal.TIRE_PRESSURE_ID, 2, 2.5, true);   // DS11/DX11 bar
        cache.update(Lynk08Vhal.TIRE_PRESSURE_ID, 4, 0.0, true);   // invalid
        cache.update(Lynk08Vhal.TIRE_PRESSURE_ID, 8, 999.0, true); // invalid
        assertEquals(2.54, cache.reading(Lynk08Vhal.Signal.TIRE_PRESSURE_FL).v, 1e-6);
        assertEquals(2.50, cache.reading(Lynk08Vhal.Signal.TIRE_PRESSURE_FR).v, 1e-6);
        assertFalse(cache.reading(Lynk08Vhal.Signal.TIRE_PRESSURE_RL).known());
        assertFalse(cache.reading(Lynk08Vhal.Signal.TIRE_PRESSURE_RR).known());

        // EVCC Open API record acceptance on P171 with real diagnostic values
        VehicleProfile.setDetectedModel(VehicleProfile.Model.GALAXY_XINGYAO_8);
        EvccApiChannel.setModeForTest(EvccApiChannel.Mode.EVCC, EvccApiChannel.State.CONNECTED);
        long now = 20_000L;
        EvccApiChannel.acceptRecord(vhalRec(Lynk08Vhal.TIRE_PRESSURE_ID, 1, "TIRE_PRESSURE", "Float", 254.0), now);
        EvccApiChannel.acceptRecord(vhalRec(Lynk08Vhal.TIRE_PRESSURE_ID, 2, "TIRE_PRESSURE", "Float", 251.0), now);
        EvccApiChannel.acceptRecord(vhalRec(Lynk08Vhal.TIRE_PRESSURE_ID, 4, "TIRE_PRESSURE", "Float", 254.0), now);
        EvccApiChannel.acceptRecord(vhalRec(Lynk08Vhal.TIRE_PRESSURE_ID, 8, "TIRE_PRESSURE", "Float", 253.0), now);
        EvccApiChannel.Reading fl = EvccApiChannel.reading(Lynk08Vhal.KEY_TIRE_P_FL, 0.5, 6.0);
        EvccApiChannel.Reading fr = EvccApiChannel.reading(Lynk08Vhal.KEY_TIRE_P_FR, 0.5, 6.0);
        EvccApiChannel.Reading rl = EvccApiChannel.reading(Lynk08Vhal.KEY_TIRE_P_RL, 0.5, 6.0);
        EvccApiChannel.Reading rr = EvccApiChannel.reading(Lynk08Vhal.KEY_TIRE_P_RR, 0.5, 6.0);
        assertNotNull(fl);
        assertNotNull(fr);
        assertNotNull(rl);
        assertNotNull(rr);
        assertEquals(2.54, fl.value, 1e-6);
        assertEquals(2.51, fr.value, 1e-6);
        assertEquals(2.54, rl.value, 1e-6);
        assertEquals(2.53, rr.value, 1e-6);

        // Out-of-range tire pressure rejected cleanly
        EvccApiChannel.acceptRecord(vhalRec(Lynk08Vhal.TIRE_PRESSURE_ID, 1, "TIRE_PRESSURE", "Float", 999.0), now + 1000L);
        assertNull(EvccApiChannel.reading(Lynk08Vhal.KEY_TIRE_P_FL, 0.5, 6.0));
    }

    private static PropertyRecord vhalRec(int id, int area, String name, String dataType, double val) {
        PropertySelector sel = new PropertySelector((long) id, "", Source.VHAL, area, null);
        PropertyDescriptor d = new PropertyDescriptor(Source.VHAL, id, "", Collections.emptyList(), "", name,
                null, "", "", area, "", dataType, "R", "", Collections.emptyList(), null, 1);
        Value v = new Value(ValueType.DOUBLE, null, null, val, null, null, "", true, Status.AVAILABLE, 1000);
        return new PropertyRecord("", sel, Source.VHAL, d, v, Status.OK, "", Collections.emptyList());
    }
}
