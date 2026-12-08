package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Platform from ro.build.product, the way the car's own builds name it (e245 EX5, p145 EX5 EM-i, e22/p22 EX2). */
public class VehiclePlatformTest {
    @Test public void aLaterDx11VariantIsNotTheOriginalPlatform() {
        assertNull(VehiclePlatform.of("se1000_dx11-a1_car"));
        assertNull(VehiclePlatform.of("se1000_dx11_a1_car"));
    }

    @Test public void knownProducts() {
        assertEquals(VehiclePlatform.LYNK_08, VehiclePlatform.of("DX11"));
        assertNull(VehiclePlatform.of("dx110_car"));
        assertNull(VehiclePlatform.of("p199"));
        assertEquals(VehiclePlatform.LYNK_07, VehiclePlatform.of("se1000_ds11_slave_car"));
        assertEquals(VehiclePlatform.GALAXY_XINGYAO_8, VehiclePlatform.of("se1000_p171_slave_car"));
        assertEquals(VehiclePlatform.EX5, VehiclePlatform.of("antora1000_e245_plus")); // this car: ro.build.product
        assertEquals(VehiclePlatform.EX5, VehiclePlatform.of("antora1000_e245_plus_car")); // its ro.product.name
        assertEquals(VehiclePlatform.EX5_EMI, VehiclePlatform.of("antora1000_P145_car"));
        assertEquals(VehiclePlatform.EX5_EMI, VehiclePlatform.of("antora1000_p145_eu")); // 2.2 OTA ro.build.product
        assertEquals(VehiclePlatform.EX2, VehiclePlatform.of("x_e22_car"));
        assertEquals(VehiclePlatform.EX2, VehiclePlatform.of("x_p22_car"));
        // Z20 (pure EV): ro.build.product / ro.product.name from the owner's 2026-11-25 diagnostic
        assertEquals(VehiclePlatform.LYNK_Z20, VehiclePlatform.of("se1000_e335_slave_car"));
        assertEquals(VehiclePlatform.LYNK_Z20, VehiclePlatform.of("se1000_e335_slave"));
        assertNull(VehiclePlatform.of("se1000_e3350_car")); // code must stand alone
    }

    @Test public void codesMustStandAloneNotInsideOtherNumbers() {
        assertNull(VehiclePlatform.of("sdk_gcar_x86_64"));
        assertNull(VehiclePlatform.of("antora1000_e2450_car"));
        assertNull(VehiclePlatform.of("v2_pro_st"));
        assertNull(VehiclePlatform.of(null));
        assertNull(VehiclePlatform.of(""));
    }

    @Test public void labelForSettings() {
        assertEquals("Geely EX5 (e245)", VehiclePlatform.label("antora1000_e245_plus_car"));
        assertEquals("Lynk & Co Z20 (e335)", VehiclePlatform.label("se1000_e335_slave_car"));
        assertEquals("Not a supported Geely (sdk_gcar_x86_64)", VehiclePlatform.label("sdk_gcar_x86_64"));
    }
}
