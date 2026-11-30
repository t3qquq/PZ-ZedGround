package t3gunworks.ads;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.IdentityHashMap;
import java.util.Map;
import zombie.ZomboidFileSystem;

/**
 * ZEDGROUND camera preset for Viewpoint (PUBG-like view). Runs on the client from the Viewpoint look hook,
 * at most once a second.
 *
 * Every preset value also becomes that setting's DEFAULT: Viewpoint's reset button (and LiveSettings.toDefault)
 * goes back to the preset, not to Viewpoint's own default.
 *
 *   LOCKED    values that change what a player can see in PvP (third-person framing). The value is put back
 *             whenever it differs, so changing it in the Viewpoint window has no lasting effect.
 *   DEFAULTS  comfort values. Written once per preset version (first start); players may change them after,
 *             and resetting brings back the preset.
 *
 * Viewpoint internals reached by reflection (checked against Viewpoint 0.1.7):
 *   viewpoint.platform.LiveSettings  static Setting find(String), static void put(String, String),
 *                                    static String value(String), static boolean save()
 *   LiveSettings$Number / $Toggle / $Choice  final field "fallback" (float / boolean / int index into "options")
 * If any of these is missing (Viewpoint update) the preset logs once and stays off.
 * Until GunWorks loads (server join) the main menu still shows Viewpoint's own defaults.
 */
final class VpPreset {
    /** Bump to write the DEFAULTS values again on every client. */
    private static final int VERSION = 1;

    private static final String[][] LOCKED = {
        {"view.thirdPersonVerticalFov", "60"},
        {"camera.fovEffects", "0.8"},
        {"camera.distance", "0.85"},
        {"camera.height", "0"},
        {"camera.side", "0"},
        {"camera.aimHeight", "0"},
        {"camera.aimSide", "0"},
    };

    private static final String[][] DEFAULTS = {
        {"view.verticalFov", "70"},
        {"view.panini", "false"},
        {"camera.headMovement", "0"},
        {"camera.shake", "0.35"},
        {"camera.hitPause", "0"},
        {"camera.melee", "0"},
        {"camera.motion", "Off"},
        {"vpbodycam.enabled", "false"},
    };

    private static Method mFind, mPut, mValue, mSave;
    private static Class<?> cNumber, cToggle, cChoice;
    private static Field fNumber, fToggle, fChoice, fOptions;
    /** Setting objects whose default has been replaced (a setting re-registered by a reload is a new object). */
    private static final Map<Object, Boolean> defaulted = new IdentityHashMap<>();
    private static boolean failed, onceDone;
    private static long nextCheck;

    private VpPreset() {}

    static void tick() {
        if (failed) return;
        long now = System.nanoTime();
        if (now < nextCheck) return;
        nextCheck = now + 1_000_000_000L;
        try {
            if (mPut == null && !bind()) return;
            for (String[] kv : LOCKED) setDefault(kv[0], kv[1]);
            for (String[] kv : DEFAULTS) setDefault(kv[0], kv[1]);
            boolean changed = false;
            if (!onceDone) {
                onceDone = true;
                if (storedVersion() < VERSION) {
                    for (String[] kv : DEFAULTS) {
                        String old = value(kv[0]);
                        put(kv[0], kv[1]);
                        changed = true;
                        Log.info("camera preset: " + kv[0] + " " + old + " -> " + kv[1] + " (first start)");
                    }
                    storeVersion();
                }
            }
            for (String[] kv : LOCKED) {
                String cur = value(kv[0]);
                if (cur == null || same(cur, kv[1])) continue;
                put(kv[0], kv[1]);
                changed = true;
                Log.info("camera preset: " + kv[0] + " " + cur + " -> " + kv[1] + " (locked by ZEDGROUND)");
            }
            if (changed) mSave.invoke(null);
        } catch (Throwable t) {
            failed = true;
            Log.warn("camera preset off: " + t);
        }
    }

    private static boolean bind() throws Exception {
        ClassLoader cl = VpPreset.class.getClassLoader();
        Class<?> ls;
        try {
            ls = Class.forName("viewpoint.platform.LiveSettings", true, cl);
        } catch (ClassNotFoundException e) {
            failed = true;
            Log.warn("camera preset off: Viewpoint settings not found");
            return false;
        }
        Method find = access(ls.getDeclaredMethod("find", String.class));
        Method put = access(ls.getDeclaredMethod("put", String.class, String.class));
        Method value = access(ls.getDeclaredMethod("value", String.class));
        Method save = access(ls.getDeclaredMethod("save"));
        cNumber = Class.forName("viewpoint.platform.LiveSettings$Number", true, cl);
        cToggle = Class.forName("viewpoint.platform.LiveSettings$Toggle", true, cl);
        cChoice = Class.forName("viewpoint.platform.LiveSettings$Choice", true, cl);
        fNumber = access(cNumber.getDeclaredField("fallback"));
        fToggle = access(cToggle.getDeclaredField("fallback"));
        fChoice = access(cChoice.getDeclaredField("fallback"));
        fOptions = access(cChoice.getDeclaredField("options"));
        mFind = find;
        mValue = value;
        mSave = save;
        mPut = put;
        Log.info("camera preset ready (version " + VERSION + ", " + LOCKED.length + " locked, "
            + DEFAULTS.length + " defaults; reset in the Viewpoint window goes back to the preset)");
        return true;
    }

    private static <T extends java.lang.reflect.AccessibleObject> T access(T o) {
        o.setAccessible(true);
        return o;
    }

    /** Makes the preset the setting's default. Skips settings not registered yet (retried next second). */
    private static void setDefault(String key, String text) throws Exception {
        Object s = mFind.invoke(null, key);
        if (s == null || defaulted.containsKey(s)) return;
        String old;
        if (cNumber.isInstance(s)) {
            old = String.valueOf(fNumber.getFloat(s));
            fNumber.setFloat(s, Float.parseFloat(text));
        } else if (cToggle.isInstance(s)) {
            old = String.valueOf(fToggle.getBoolean(s));
            fToggle.setBoolean(s, Boolean.parseBoolean(text));
        } else if (cChoice.isInstance(s)) {
            String[] options = (String[]) fOptions.get(s);
            int at = -1;
            for (int i = 0; options != null && i < options.length; i++) {
                if (options[i].equalsIgnoreCase(text)) at = i;
            }
            if (at < 0) {
                defaulted.put(s, Boolean.TRUE);
                Log.warn("camera preset: " + key + " has no option \"" + text + "\"; its default is unchanged");
                return;
            }
            int was = fChoice.getInt(s);
            old = options != null && was >= 0 && was < options.length ? options[was] : String.valueOf(was);
            fChoice.setInt(s, at);
        } else {
            defaulted.put(s, Boolean.TRUE);
            Log.warn("camera preset: " + key + " is an unknown setting type (" + s.getClass().getName() + ")");
            return;
        }
        defaulted.put(s, Boolean.TRUE);
        Log.info("camera preset: default of " + key + " " + old + " -> " + text);
    }

    private static String value(String key) throws Exception {
        Object v = mValue.invoke(null, key);
        return v == null ? null : v.toString();
    }

    private static void put(String key, String text) throws Exception {
        mPut.invoke(null, key, text);
    }

    private static boolean same(String cur, String want) {
        try {
            return Math.abs(Double.parseDouble(cur.trim()) - Double.parseDouble(want)) < 1e-3;
        } catch (NumberFormatException e) {
            return cur.trim().equalsIgnoreCase(want);
        }
    }

    private static File marker() {
        return new File(new File(ZomboidFileSystem.instance.getCacheDir(), "GunWorks"), "camera_preset.txt");
    }

    private static int storedVersion() {
        try {
            File f = marker();
            if (!f.isFile()) return 0;
            return Integer.parseInt(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void storeVersion() {
        try {
            File f = marker();
            f.getParentFile().mkdirs();
            Files.write(f.toPath(), String.valueOf(VERSION).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Log.warn("camera preset: could not write " + marker() + " (" + t + "); first-start values will be written again next time");
        }
    }
}
