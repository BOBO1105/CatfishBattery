package com.catfish.battery;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Real layouts and dialogs on a running firmware VM; no telemetry fixtures, saved settings or authorization edits. */
public final class UiSmokeInstrumentation extends Instrumentation {
    private volatile Activity current;
    private Bundle args;
    private final JSONArray captures = new JSONArray();

    @Override public void onCreate(Bundle arguments) { args = arguments; start(); }
    @Override public void callActivityOnResume(Activity activity) {
        super.callActivityOnResume(activity);
        current = activity;
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            // Refuse physical devices even if someone accidentally invokes this test APK there.
            if (!android.os.Build.HARDWARE.contains("ranchu") && !android.os.Build.HARDWARE.contains("goldfish"))
                throw new AssertionError("Firmware VM required");
            if (args != null && "true".equals(args.getString("trendCheck"))) {
                runTrendRenderCheck(result);
                finish(Activity.RESULT_OK, result);
                return;
            }
            getUiAutomation(); // attach before launching; OEM automation setup can change the active window
            Intent start = new Intent(getTargetContext(), BatteryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // singleTask and OEM secondary displays can resume an existing Activity instead of creating the one
            // startActivitySync waits for. Wait for our actual resume callback with a bounded timeout instead.
            // Start explicitly as the active Android user; some head-unit ROMs block a background Context launch
            // from instrumentation even though the same Activity opens normally from the launcher / adb shell.
            String user = args == null ? null : args.getString("user");
            if (user == null || !user.matches("[0-9]+")) throw new AssertionError("Active user argument required");
            try (java.io.InputStream launched = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    getUiAutomation().executeShellCommand("am start --user " + user + " -n "
                            + start.getComponent().flattenToString()))) {
                byte[] output = new byte[1024];
                while (launched.read(output) >= 0) { /* drain the bounded launch response */ }
            }
            long deadline = SystemClock.elapsedRealtime() + 45_000;
            while (!(current instanceof BatteryActivity) && SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(100);
            if (!(current instanceof BatteryActivity)) throw new AssertionError("BatteryActivity did not resume");
            SystemClock.sleep(4_000);
            onUi(() -> {
                // The dedicated dialog checks below do not depend on or alter this VM's EVCC grant.
                Field f = BatteryActivity.class.getDeclaredField("evccPrompt");
                f.setAccessible(true);
                Dialog existing = (Dialog) f.get(current);
                if (existing != null) existing.dismiss();
                Field policy = BatteryActivity.class.getDeclaredField("authorizationCheck");
                policy.setAccessible(true);
                Object check = policy.get(current);
                Field phase = check.getClass().getDeclaredField("phase");
                phase.setAccessible(true);
                phase.setInt(check, 3);
            });
            String[] pages = {"status", "cells", "energy", "charging", "history", "health", "data", "settings"};
            for (String page : pages) {
                onUi(() -> {
                    int id = getTargetContext().getResources().getIdentifier("battery_tab_" + page, "id", getTargetContext().getPackageName());
                    View tab = current.findViewById(id);
                    if (tab.getVisibility() != View.VISIBLE) throw new AssertionError("Missing tab: " + page);
                    tab.performClick();
                    if (!tab.isSelected()) throw new AssertionError("Tab did not select: " + page);
                });
                capture(page, current.getWindow().getDecorView());
                if ("status".equals(page) || "cells".equals(page)) checkPackNavigation("cells".equals(page));
            }
            View settings = null;
            ViewGroup slot = current.findViewById(R.id.battery_page_slot);
            Class<?> settingsClass = appClass("SettingsPage");
            for (int i = 0; i < slot.getChildCount(); i++) if (settingsClass.isInstance(slot.getChildAt(i))) settings = slot.getChildAt(i);
            final View settingsPage = settings;
            if (settingsPage == null) throw new AssertionError("Missing settings page");
            Field sections = settingsClass.getDeclaredField("VIEWS");
            sections.setAccessible(true);
            Method showView = accessibleMethod(settingsClass, "showView", String.class);
            for (String section : (String[]) sections.get(null)) {
                onUi(() -> showView.invoke(settingsPage, section));
                capture("settings-" + section, current.getWindow().getDecorView());
            }
            final Dialog[] dialog = new Dialog[1];
            onUi(() -> dialog[0] = (Dialog) accessibleMethod(appClass("BatteryDialog"), "showEvccAuthorization",
                    android.content.Context.class, Runnable.class).invoke(null, current, null));
            capture("authorization", dialog[0].getWindow().getDecorView());
            clickText(dialog[0].getWindow().getDecorView(), translated("Later"));
            if (dialog[0].isShowing()) throw new AssertionError("Later did not close dialog");
            onUi(() -> {
                showView.invoke(settingsPage, "connection");
                Method open = settingsClass.getDeclaredMethod("configureCanOdometer");
                open.setAccessible(true);
                open.invoke(settingsPage);
                Field f = settingsClass.getDeclaredField("odometerDialog");
                f.setAccessible(true);
                dialog[0] = (Dialog) f.get(settingsPage);
            });
            capture("odometer", dialog[0].getWindow().getDecorView());
            onUi(() -> {
                EditText edit = (EditText) find(dialog[0].getWindow().getDecorView(), v -> v instanceof EditText);
                edit.requestFocus();
                current.getSystemService(InputMethodManager.class).showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT);
            });
            SystemClock.sleep(1_200);
            capture("odometer-keyboard", dialog[0].getWindow().getDecorView());
            onUi(() -> {
                EditText edit = (EditText) find(dialog[0].getWindow().getDecorView(), v -> v instanceof EditText);
                current.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(edit.getWindowToken(), 0);
                edit.setText("0xNOT_AN_ID"); // invalid; validation must leave the modal open without saving
            });
            clickText(dialog[0].getWindow().getDecorView(), translated("Save"));
            if (!dialog[0].isShowing()) throw new AssertionError("Invalid signal was accepted");
            capture("odometer-validation", dialog[0].getWindow().getDecorView());
            clickText(dialog[0].getWindow().getDecorView(), translated("Cancel"));
            onUi(() -> current.findViewById(R.id.battery_tab_status).performClick());
            result.putString("result", "PASS " + captures.length() + " captures");
            result.putString("views", captures.toString());
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            result.putString("failure", android.util.Log.getStackTraceString(e));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    // Some OEMs load the test and app APKs in different class loaders, so same-package Java access is insufficient.
    // Reflection stays in this VM-only test APK; production classes do not need a public test surface.
    private Class<?> appClass(String name) throws ClassNotFoundException {
        return Class.forName("com.catfish.battery." + name, true, current.getClass().getClassLoader());
    }

    private static Method accessibleMethod(Class<?> owner, String name, Class<?>... arguments) throws Exception {
        Method method = owner.getDeclaredMethod(name, arguments);
        method.setAccessible(true);
        return method;
    }

    private String translated(String text) throws Exception {
        return (String) accessibleMethod(appClass("I18n"), "t", String.class).invoke(null, text);
    }

    private interface Checked { void run() throws Exception; }
    private void onUi(Checked action) {
        final Throwable[] failure = new Throwable[1];
        runOnMainSync(() -> { try { action.run(); } catch (Throwable e) { failure[0] = e; } });
        if (failure[0] != null) throw new AssertionError(failure[0]);
    }

    private interface Match { boolean matches(View view); }
    private View find(View view, Match match) {
        if (!view.isShown()) return null;
        if (match.matches(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), match);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void clickText(View root, String text) {
        onUi(() -> {
            View view = find(root, v -> v instanceof TextView && v.isClickable() && text.contentEquals(((TextView) v).getText()));
            if (view == null || !view.performClick()) throw new AssertionError("Cannot click " + text);
        });
    }

    private void capture(String name, View root) throws Exception {
        SystemClock.sleep(1_500); // allow the OEM compositor to present the new page before taking its screenshot
        onUi(() -> {
            if (!root.hasWindowFocus()) throw new AssertionError("Capture window is not focused: " + name);
        });
        // Some Android 9 OEM UiAutomation implementations return an old screenshot from another app.
        // Read the current display through screencap and still verify the actual focused window above.
        Bitmap bitmap;
        try (java.io.InputStream screen = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                getUiAutomation().executeShellCommand("screencap -p"))) {
            bitmap = android.graphics.BitmapFactory.decodeStream(screen);
        }
        if (bitmap == null) throw new AssertionError("No screenshot");
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded);
        bitmap.recycle();
        // Multi-user OEM VMs need not expose their external storage to adb. Export only these test screenshots
        // through the instrumentation result pipe, in bounded chunks below Binder's transaction limit.
        String png = android.util.Base64.encodeToString(encoded.toByteArray(), android.util.Base64.NO_WRAP);
        for (int offset = 0; offset < png.length(); offset += 48_000) {
            Bundle chunk = new Bundle();
            chunk.putString("imageName", name);
            chunk.putString("imageChunk", png.substring(offset, Math.min(offset + 48_000, png.length())));
            sendStatus(1, chunk);
        }
        JSONObject entry = new JSONObject();
        onUi(() -> {
            if (root == current.getWindow().getDecorView()) checkHeader();
            Rect area = new Rect();
            root.getWindowVisibleDisplayFrame(area);
            entry.put("name", name).put("visibleFrame", area.toShortString())
                    .put("dpi", root.getResources().getDisplayMetrics().densityDpi);
            JSONArray texts = new JSONArray();
            collect(root, texts);
            entry.put("texts", texts);
        });
        captures.put(entry);
        Bundle progress = new Bundle(); progress.putString("capture", name); sendStatus(0, progress);
    }

    private void checkHeader() {
        TextView title = current.findViewById(R.id.battery_app_title);
        TextView badge = current.findViewById(R.id.battery_data_status);
        Rect a = new Rect(), b = new Rect();
        if (!title.getGlobalVisibleRect(a) || !badge.getGlobalVisibleRect(b) || badge.getText().length() == 0)
            throw new AssertionError("Missing app title or global data status");
        if (b.left < a.right || b.top >= a.bottom || b.bottom <= a.top || b.width() != badge.getWidth())
            throw new AssertionError("Title/status clipped or overlapping");
        float density = title.getResources().getDisplayMetrics().density;
        if (b.left - a.right > Math.ceil(12 * density)) throw new AssertionError("Status is not beside the title");
    }

    private void checkPackNavigation(boolean cells) throws Exception {
        onUi(() -> {
            if (!cells) {
                View scale = find(current.getWindow().getDecorView(), v -> "pack_sensor_legend".equals(v.getTag()));
                View facts = find(current.getWindow().getDecorView(), v -> "pack_temperature_facts".equals(v.getTag()));
                Rect a = new Rect(), b = new Rect();
                if (scale == null || facts == null || !scale.getGlobalVisibleRect(a) || !facts.getGlobalVisibleRect(b)
                        || Math.abs(a.left - b.left) > 1 || Math.abs(a.right - b.right) > 1)
                    throw new AssertionError("Temperature legend does not align with temperature facts");
            }
            for (int id : new int[]{R.id.battery_tab_status, R.id.battery_tab_cells}) {
                View button = current.findViewById(id);
                Rect hit = new Rect();
                if (button == null || !button.getGlobalVisibleRect(hit) || hit.width() != button.getWidth()
                        || hit.height() != button.getHeight())
                    throw new AssertionError("Pack navigation clipped");
                if (button.getHeight() < 60 * button.getResources().getDisplayMetrics().density)
                    throw new AssertionError("Pack navigation touch target too small");
            }
            View content = find(current.getWindow().getDecorView(), v -> v.getClass().getSimpleName().equals("StatusPage"));
            boolean shown = (boolean) accessibleMethod(content.getClass(), "cellsShown").invoke(content);
            if (shown != cells) throw new AssertionError("Selected tab does not match pack content");
        });
    }

    private void sendPng(String name, Bitmap bitmap) {
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded);
        String png = android.util.Base64.encodeToString(encoded.toByteArray(), android.util.Base64.NO_WRAP);
        for (int offset = 0; offset < png.length(); offset += 48_000) {
            Bundle chunk = new Bundle();
            chunk.putString("imageName", name);
            chunk.putString("imageChunk", png.substring(offset, Math.min(offset + 48_000, png.length())));
            sendStatus(1, chunk);
        }
    }

    /**
     * Detached offscreen render of PackSchematicView's charging/trip SOC trend header on this VM's real Android fonts.
     * Never modifies the live activity, saved settings, history or authorization.
     */
    private void runTrendRenderCheck(Bundle result) throws Exception {
        Class<?> i18n = Class.forName("com.catfish.battery.I18n", true, getTargetContext().getClassLoader());
        Class<?> viewClass = Class.forName("com.catfish.battery.PackSchematicView", true, getTargetContext().getClassLoader());
        Class<?> trendClass = Class.forName("com.catfish.battery.SocTrend", true, getTargetContext().getClassLoader());
        Method getZh = accessibleMethod(i18n, "zh");
        Method setZh = accessibleMethod(i18n, "setZh", boolean.class);
        Method setNight = accessibleMethod(viewClass, "setNight", boolean.class);
        Method setTrend = accessibleMethod(viewClass, "setTrend", trendClass);
        Method trendOf = accessibleMethod(trendClass, "of", JSONObject.class, JSONObject.class, long.class, java.util.TimeZone.class);
        boolean wasZh = (boolean) getZh.invoke(null);
        try {
            long now = 1796261400000L; // 2026-12-03 09:30 +08
            long min = 60_000L;
            java.util.TimeZone tz = java.util.TimeZone.getTimeZone("Asia/Shanghai");
            Object[][] cases = {
                    {"trend-charge-zh-day", true, false, 65L, 38.6, 49.2, 100.0, true},
                    {"trend-charge-zh-night", true, true, 65L, 38.6, 49.2, 100.0, true},
                    {"trend-charge-long-zh-day", true, false, 775L, 12.0, 96.4, 100.0, true},
                    {"trend-charge-en-day", false, false, 125L, 61.0, 83.0, 100.0, true},
                    {"trend-trip-zh-day", true, false, 85L, 88.4, 74.2, Double.NaN, false},
            };
            for (Object[] c : cases) {
                String name = (String) c[0];
                boolean zh = (boolean) c[1], night = (boolean) c[2], charging = (boolean) c[7];
                long mins = (long) c[3];
                double socStart = (double) c[4], socEnd = (double) c[5], target = (double) c[6];
                long start = now - mins * min;
                JSONArray pts = new JSONArray();
                for (int k = 0; k <= 10; k++) {
                    long ts = start + mins * min * k / 10;
                    double soc = socStart + (socEnd - socStart) * k / 10.0;
                    pts.put(new JSONArray().put(ts).put(soc).put(0).put(20).put(3));
                }
                JSONObject history = new JSONObject().put("points", pts)
                        .put("live", charging ? new JSONObject().put("start", start) : JSONObject.NULL);
                JSONObject flow = new JSONObject();
                if (Double.isFinite(target)) flow.put("targetSoc", target);
                JSONObject data = new JSONObject().put("streamConnected", true)
                        .put("gear", charging ? 4 : 8)
                        .put("leftParkMs", charging ? 0L : start)
                        .put("flow", flow);
                Bitmap[] out = new Bitmap[1];
                onUi(() -> {
                    setZh.invoke(null, zh);
                    Object trend = trendOf.invoke(null, history, data, now, tz);
                    java.lang.reflect.Constructor<?> ctor = viewClass.getDeclaredConstructor(android.content.Context.class);
                    ctor.setAccessible(true);
                    View v = (View) ctor.newInstance(getTargetContext());
                    setNight.invoke(v, night);
                    setTrend.invoke(v, trend);
                    int w = 1860, h = 580;
                    v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                    v.layout(0, 0, w, h);
                    Bitmap full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    v.draw(new android.graphics.Canvas(full));
                    out[0] = Bitmap.createBitmap(full, 0, 0, 920, 260);
                    full.recycle();
                });
                sendPng(name, out[0]);
                out[0].recycle();
            }
            result.putString("result", "PASS trendCheck 5 renders");
        } finally {
            onUi(() -> setZh.invoke(null, wasZh));
        }
    }

    private void collect(View v, JSONArray out) throws Exception {
        if (!v.isShown()) return;
        if (v instanceof TextView) {
            TextView text = (TextView) v;
            Rect bounds = new Rect();
            if (v.getGlobalVisibleRect(bounds)) out.put(new JSONObject().put("text", text.getText())
                    .put("sizePx", text.getTextSize()).put("bounds", bounds.toShortString())
                    .put("width", v.getWidth()).put("height", v.getHeight()));
        }
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) collect(((ViewGroup) v).getChildAt(i), out);
    }
}
