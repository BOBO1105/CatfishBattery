package com.catfish.battery;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which Geely the app runs on, from ro.product.name (Build.PRODUCT): e245 = EX5, p145 = EX5 EM-i / Starray,
 * e22 or p22 = EX2. The code must stand alone between non-alphanumerics ("antora1000_e245_plus_car"), so a number
 * that merely contains it does not match. Null = not a supported Geely (an emulator, another device).
 * Do not use ro.product.model or the APVP config folder name: this EX5 (e245) ships its APVP table as p145_j1.
 */
enum VehiclePlatform {
    EX5("Geely EX5"), EX5_EMI("Geely EX5 EM-i"), EX2("Geely EX2"), LYNK_08("Lynk & Co 08"),
    // Lynk & Co 07 EM-P (PHEV, se1000_ds11_slave) and Galaxy Xingyao 8 (PHEV, se1000_p171_slave):
    // SiEngine SE1000 hybrids sharing DX11 VHAL IDs with APVP tire temps & BookChrgnTarValFb.
    LYNK_07("Lynk & Co 07"), GALAXY_XINGYAO_8("Galaxy Xingyao 8"),
    // Lynk & Co Z20 (pure EV, se1000_e335_slave). Same SiEngine VHAL signal ids as the DX11 Lynk 08 but a BEV.
    LYNK_Z20("Lynk & Co Z20");

    private static final Pattern CODE = Pattern.compile("(?<![a-z0-9])(e245|p145|e22|p22|dx11|ds11|p171|e335)(?![a-z0-9])");
    private static final Pattern DX11_VARIANT = Pattern.compile("(?<![a-z0-9])dx11[-_]a[0-9]+(?![a-z0-9])");
    final String title;

    VehiclePlatform(String title) { this.title = title; }

    static boolean isDx11Variant(String product) {
        return product != null && DX11_VARIANT.matcher(product.toLowerCase(Locale.ROOT)).find();
    }

    static VehiclePlatform of(String product) {
        if (isDx11Variant(product)) return null;
        Matcher m = CODE.matcher(product == null ? "" : product.toLowerCase(Locale.ROOT));
        if (!m.find()) return null;
        switch (m.group(1)) {
            case "e245": return EX5;
            case "p145": return EX5_EMI;
            case "dx11": return LYNK_08;
            case "ds11": return LYNK_07;
            case "p171": return GALAXY_XINGYAO_8;
            case "e335": return LYNK_Z20;
            default: return EX2;
        }
    }

    static String label(String product) {
        VehiclePlatform p = of(product);
        if (p == null) return "Not a supported Geely (" + product + ")";
        Matcher m = CODE.matcher(product.toLowerCase(Locale.ROOT));
        //noinspection ResultOfMethodCallIgnored
        m.find();
        return p.title + " (" + m.group(1) + ")";
    }

    static VehiclePlatform current() { return of(android.os.Build.PRODUCT); }
}
