package t3gunworks.ads;

import java.lang.reflect.Field;
import java.util.Locale;
import viewpoint.platform.GlProgram;

/**
 * 1.9.0: PUBG-style scope window without a second render. The whole view is zoomed and the own arms/gun are drawn
 * squeezed (ADS), so the scope tube is seen from inside: its far end, turrets and the barrel would show through the
 * eyepiece. Viewpoint's model shaders already cut the local player's own model near the camera (lib/camera_clear.glsl,
 * kind 1 = SELF); this adds one more cut there: SELF fragments inside the cone from the camera through the eyepiece
 * and farther than half the eyepiece distance are discarded, so the eyepiece shows only the (zoomed) world.
 *
 * Uniforms (render space, set in CameraClear.apply): uGwLens0 = camera eye xyz, near distance along the axis;
 * uGwLens1 = axis xyz (unit), tan of the cone half-angle (0 = off).
 */
public final class LensMask {
    static final String MARK = "gwLensCut";
    private static final String HOOK = "void cameraClear(vec3 p, int kind) {";
    private static final String INJECT =
        "uniform vec4 uGwLens0;\n"
        + "uniform vec4 uGwLens1;\n"
        + "bool " + MARK + "(vec3 p, int kind) {\n"
        + "  if (kind != 1 || uGwLens1.w <= 0.0) return false;\n"
        + "  vec3 v = p - uGwLens0.xyz;\n"
        + "  float a = dot(v, uGwLens1.xyz);\n"
        + "  if (a < uGwLens0.w) return false;\n"
        + "  vec3 off = v - uGwLens1.xyz * a;\n"
        + "  return dot(off, off) < a * a * uGwLens1.w * uGwLens1.w;\n"
        + "}\n";

    static volatile int injected;
    private static volatile boolean hookMissing;
    private static boolean relinkTried;
    static boolean disabled;

    // cone for this frame (written by ADS on the game thread, read in CameraClear.apply on the render thread)
    static volatile boolean on;
    static volatile float ax, ay, az, near, tan;

    private static Field fEyeX, fEyeY, fEyeZ;
    private static boolean eyeFieldsTried;
    private static boolean firstApplyLogged;

    private LensMask() {
    }

    /** Shaders.read exit: adds the cone cut to camera_clear.glsl. */
    public static String patchSource(String name, String src) {
        if (src == null || name == null || !name.endsWith("camera_clear.glsl") || src.contains(MARK)) {
            return src;
        }
        int i = src.indexOf(HOOK);
        if (i < 0) {
            if (!hookMissing) {
                hookMissing = true;
                Log.info("lens mask: camera_clear.glsl has no '" + HOOK + "' (Viewpoint changed?) - scope window stays open");
            }
            return src;
        }
        String out = src.substring(0, i) + INJECT + HOOK + "\n  if (" + MARK + "(p, kind)) discard;" + src.substring(i + HOOK.length());
        injected++;
        Log.info("lens mask: cone cut added to " + name + " (" + injected + ")");
        return out;
    }

    /** Render thread, start of a frame: programs compiled before GunWorks loaded are relinked once. */
    public static void ensureCompiled() {
        if (relinkTried || disabled) {
            return;
        }
        relinkTried = true;
        if (injected > 0) {
            Log.info("lens mask: shaders already carry the cone cut");
            return;
        }
        try {
            long t0 = System.nanoTime();
            String err = GlProgram.relinkAll(GlProgram.pack());
            long ms = (System.nanoTime() - t0) / 1000000L;
            if (err != null) {
                disabled = true;
                Log.info("lens mask: relink failed after " + ms + " ms, old shaders kept - " + err);
            } else if (injected == 0) {
                disabled = true;
                Log.info("lens mask: relinked in " + ms + " ms but camera_clear.glsl was not read - scope window stays open");
            } else {
                Log.info("lens mask: shaders relinked with the cone cut in " + ms + " ms");
            }
        } catch (Throwable t) {
            disabled = true;
            Log.error("lens mask relink", t);
        }
    }

    /** CameraClear.apply exit: hands the cone to the program being drawn with. */
    public static void apply(Object program) {
        if (disabled || !(program instanceof GlProgram)) {
            return;
        }
        GlProgram p = (GlProgram) program;
        if (!p.has("uGwLens1")) {
            return;
        }
        if (!on || !eyeFields()) {
            p.set("uGwLens1", 0.0F, 0.0F, 0.0F, 0.0F);
            return;
        }
        try {
            float ex = fEyeX.getFloat(null), ey = fEyeY.getFloat(null), ez = fEyeZ.getFloat(null);
            p.set("uGwLens0", ex, ey, ez, near);
            p.set("uGwLens1", ax, ay, az, tan);
            if (!firstApplyLogged) {
                firstApplyLogged = true;
                Log.info(String.format(Locale.ROOT, "lens mask: first cut eye=(%.3f,%.3f,%.3f) axis=(%.3f,%.3f,%.3f) near=%.4f tan=%.4f",
                    ex, ey, ez, ax, ay, az, near, tan));
            }
        } catch (Throwable t) {
            disabled = true;
            Log.error("lens mask apply", t);
        }
    }

    /** 1.10.0: Viewpoint's first-person eye (the point its body clear is centred on), for diagnostics. */
    public static boolean readEye(float[] out) {
        if (!eyeFields()) {
            return false;
        }
        try {
            out[0] = fEyeX.getFloat(null);
            out[1] = fEyeY.getFloat(null);
            out[2] = fEyeZ.getFloat(null);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean eyeFields() {
        if (!eyeFieldsTried) {
            eyeFieldsTried = true;
            try {
                Class<?> c = Class.forName("viewpoint.render.CameraClear");
                fEyeX = c.getDeclaredField("eyeX");
                fEyeY = c.getDeclaredField("eyeY");
                fEyeZ = c.getDeclaredField("eyeZ");
                fEyeX.setAccessible(true);
                fEyeY.setAccessible(true);
                fEyeZ.setAccessible(true);
            } catch (Throwable t) {
                fEyeX = null;
                Log.info("lens mask: CameraClear eye not readable (" + t + ") - scope window stays open");
            }
        }
        return fEyeX != null;
    }
}
