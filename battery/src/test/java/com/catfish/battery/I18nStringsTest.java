package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Test;

/** Every English literal the pages show through I18n or the page text helpers has a Chinese translation. */
public class I18nStringsTest {
    private static final File SRC = new File("src/main/java/com/catfish/battery");
    /** Calls whose first string argument is page text: I18n.t / I18n.f and the page builders that translate. */
    private static final Pattern CALL = Pattern.compile(
            "(?:I18n\\.t|I18n\\.f|ChargingUi\\.set\\([^,()]+,|\\bui\\.title|\\bui\\.button|\\bh3|\\bprow\\([^,()]+,|\\bfact\\([^,()]+,|\\bhint|\\btile\\([^,()]+,|\\btoggle|\\bnote\\([^,()]+,|\\bitem\\([^,()]+,)\\s*\\(?\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    @After public void english() { I18n.setZh(false); }

    @Test public void everyTranslatedLiteralHasChinese() throws Exception {
        TreeSet<String> missing = new TreeSet<>();
        File[] files = SRC.listFiles((d, n) -> n.endsWith(".java") && !n.startsWith("I18n") && !n.startsWith("BatteryWebPages")
                && !n.startsWith("BatteryWindowStyle"));
        assertTrue(files != null && files.length > 20);
        Map<String, String> table = I18n.table();
        for (File f : files) {
            String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                    .replaceAll("\"\\s*\\+?\\s*\\n\\s*\\+?\\s*\"", ""); // join "a" +\n "b"
            Matcher m = CALL.matcher(src);
            while (m.find()) {
                String s = unescape(m.group(1));
                if (s.isEmpty() || !s.matches("(?s).*[A-Za-z]{2,}.*")) continue;
                if (!table.containsKey(s)) missing.add(f.getName() + ": " + s);
            }
        }
        assertEquals("untranslated: " + missing, 0, missing.size());
    }

    @Test public void formatsKeepTheirArguments() {
        for (Map.Entry<String, String> e : I18n.table().entrySet()) {
            assertEquals(e.getKey(), count(e.getKey()), count(e.getValue()));
        }
    }

    @Test public void chineseIsUsedOnlyWhenOn() {
        I18n.setZh(false);
        assertEquals("Charging", I18n.t("Charging"));
        I18n.setZh(true);
        assertEquals("充电中", I18n.t("Charging"));
        assertEquals("unknown text stays", I18n.t("unknown text stays"));
        assertEquals("电池已充到 80 %", I18n.f("Battery charged to %d %%", 80));
        assertEquals("1 小时 5 分钟", UiFormat.duration(65));
    }

    private static int count(String s) {
        Matcher m = Pattern.compile("%(?:\\d\\$)?[sd]").matcher(s);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) { b.append(c); continue; }
            char n = s.charAt(++i);
            if (n == 'u') { b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; }
            else if (n == 'n') b.append('\n');
            else b.append(n);
        }
        return b.toString();
    }
}
