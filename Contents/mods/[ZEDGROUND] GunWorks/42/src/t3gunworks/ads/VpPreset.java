package t3gunworks.ads;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import zombie.ZomboidFileSystem;

/**
 * ZEDGROUND camera preset for Viewpoint (PUBG-like view). Runs on the client from the Viewpoint look hook,
 * at most once a second.
 *
 *   LOCKED  values that change what a player can see in PvP (third-person framing). Put back whenever they
 *           differ, so changing them in the Viewpoint window has no lasting effect.
 *   ONCE    comfort defaults written on the first start of each preset version; players may change them after.
 *
 * Viewpoint's settings are reached by reflection: viewpoint.platform.LiveSettings
 *   static void put(String key, String text)   sets a registered setting, or keeps the text until it registers
 *   static String value(String key)            current text, null when not registered yet
 *   static boolean save()                      writes viewpoint-live.properties
 * If any of these is missing (Viewpoint update) the preset logs once and stays off.
 */
final class VpPreset {
    /** Bump to write the ONCE values again on every client. */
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

    private static final String[][] ONCE = {
        {"view.verticalFov", "70"},
        {"view.panini", "false"},
        {"camera.headMovement", "0"},
        {"camera.shake", "0.35"},
        {"camera.hitPause", "0"},
        {"camera.melee", "0"},
        {"camera.motion", "Off"},
        {"vpbodycam.enabled", "false"},
    };

    private static Method mPut, mValue, mSave;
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
            boolean changed = false;
            if (!onceDone) {
                onceDone = true;
                if (storedVersion() < VERSION) {
                    for (String[] kv : ONCE) {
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
        Class<?> ls;
        try {
            ls = Class.forName("viewpoint.platform.LiveSettings", true, VpPreset.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            failed = true;
            Log.warn("camera preset off: Viewpoint settings not found");
            return false;
        }
        Method put = ls.getDeclaredMethod("put", String.class, String.class);
        Method value = ls.getDeclaredMethod("value", String.class);
        Method save = ls.getDeclaredMethod("save");
        put.setAccessible(true);
        value.setAccessible(true);
        save.setAccessible(true);
        mValue = value;
        mSave = save;
        mPut = put;
        Log.info("camera preset ready (version " + VERSION + ", " + LOCKED.length + " locked, " + ONCE.length + " first-start values)");
        return true;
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
