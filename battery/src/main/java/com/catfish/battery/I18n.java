package com.catfish.battery;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.Locale;
import java.util.Map;

/**
 * App language: Chinese (default) or English, chosen in Settings > Preferences. The pages build most text in pure Java
 * (models are unit tested without Android), so text is keyed by its English source: {@code t("Charging")} returns the
 * Chinese from {@link I18nStrings} when Chinese is on, else the English unchanged. A missing translation shows the
 * English, never a blank; I18nStringsTest fails the build when a t("...") literal has no Chinese.
 * Android resources (app name, tabs, notification) follow the same choice through {@link #wrap(Context)}.
 */
final class I18n {
    static final String PREFS = "app_prefs", KEY = "language", ZH = "zh", EN = "en";

    /** English until init() runs, so unit tests read the English source text. */
    private static volatile boolean zh;

    private I18n() { }

    static boolean zh() { return zh; }

    static void setZh(boolean on) { zh = on; }

    /** Reads the saved language; Chinese when none was ever saved. */
    static void init(Context context) {
        zh = !EN.equals(prefs(context).getString(KEY, ZH));
    }

    static String language(Context context) { return prefs(context).getString(KEY, ZH); }

    static void save(Context context, String language) {
        prefs(context).edit().putString(KEY, EN.equals(language) ? EN : ZH).apply();
        zh = !EN.equals(language);
    }

    /** {@code base} with the app language's locale, for resources and number formats of system widgets. */
    static Context wrap(Context base) {
        init(base);
        Configuration c = new Configuration(base.getResources().getConfiguration());
        c.setLocale(zh ? Locale.SIMPLIFIED_CHINESE : Locale.ENGLISH);
        return base.createConfigurationContext(c);
    }

    static java.util.Locale locale() { return zh ? Locale.SIMPLIFIED_CHINESE : Locale.ENGLISH; }

    static String t(String english) {
        if (!zh || english == null) return english;
        String out = I18nStrings.MAP.get(english);
        return out == null ? english : out;
    }

    /** {@link String#format} on the translated pattern; numbers always in US digits (the pages' style). */
    static String f(String englishPattern, Object... args) {
        return String.format(Locale.US, t(englishPattern), args);
    }

    static Map<String, String> table() { return I18nStrings.MAP; }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext() == null
                ? context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                : context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
