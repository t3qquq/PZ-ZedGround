package t3gunworks.ads;

import java.lang.reflect.Field;
import java.util.Locale;
import org.joml.Matrix4f;

/**
 * 1.10.1 (ZEDGROUND): Viewpoint 0.1.7 draws the hands and the gun with their own camera (WorldRenderer.handView, built
 * in SceneDrawer.hand() from CameraShot.handYaw / handPitch and a carried eye), not with the world camera
 * (SceneDrawer.view). Every ADS calculation here - the pose solve, the dot, the lens - is made for the world camera, so
 * the gun trailed the reticle while turning and sat beside it when still. While the sights are coming up the hand camera
 * is blended onto the world camera, and once up it is the world camera.
 */
public final class HandCamera {
    private static Field fView, fHandView;
    private static boolean tried, broken, firstLogged;
    private static float maxDeg, maxMm;
    private static int frames;

    private HandCamera() {
    }

    private static boolean fields() {
        if (!tried) {
            tried = true;
            try {
                fView = VP.cls("viewpoint.SceneDrawer").getDeclaredField("view");
                fView.setAccessible(true);
                fHandView = VP.cls("viewpoint.render.WorldRenderer").getDeclaredField("handView");
                fHandView.setAccessible(true);
                Log.info("hand camera: Viewpoint view and handView found");
            } catch (Throwable t) {
                fView = null;
                Log.info("hand camera: Viewpoint view / handView not found (" + t + ") - the gun keeps Viewpoint's hand camera");
            }
        }
        return fView != null && fHandView != null;
    }

    /** SceneDrawer.hand() exit. */
    public static void afterHand() {
        if (broken) {
            return;
        }
        try {
            float e = ADS.eShared;
            if (e <= 0.02F || ADS.P == null || !VP.firstPerson() || VP.freeCam()) {
                if (frames > 0) {
                    Log.info(String.format(Locale.ROOT, "hand camera: was up to %.2f deg / %.1f mm off the world camera over %d aimed frames (weapon=%s)",
                        maxDeg, maxMm, frames, ADS.P != null ? ADS.P.weaponId : "?"));
                    frames = 0;
                    maxDeg = 0.0F;
                    maxMm = 0.0F;
                }
                return;
            }
            if (!fields()) {
                return;
            }
            Matrix4f view = (Matrix4f) fView.get(null);
            Matrix4f hand = (Matrix4f) fHandView.get(null);
            if (view == null || hand == null) {
                return;
            }
            // how far Viewpoint's own hand camera is from the world camera this frame (before it is replaced)
            float dot = view.m02() * hand.m02() + view.m12() * hand.m12() + view.m22() * hand.m22();
            float deg = (float) Math.toDegrees(Math.acos(Math.max(-1.0F, Math.min(1.0F, dot))));
            float dx = view.m30() - hand.m30(), dy = view.m31() - hand.m31(), dz = view.m32() - hand.m32();
            float mm = (float) Math.sqrt(dx * dx + dy * dy + dz * dz) * 1000.0F;
            if (Float.isFinite(deg) && Float.isFinite(mm)) {
                if (deg > maxDeg) maxDeg = deg;
                if (mm > maxMm) maxMm = mm;
                frames++;
            }
            float w = Math.min(1.0F, (e - 0.02F) / 0.25F);
            if (w >= 0.999F) {
                hand.set(view);
            } else {
                hand.lerp(view, w);
            }
            if (!firstLogged) {
                firstLogged = true;
                Log.info(String.format(Locale.ROOT, "hand camera: first aimed frame, hand camera %.2f deg / %.1f mm off the world camera, blend %.2f", deg, mm, w));
            }
        } catch (Throwable t) {
            broken = true;
            Log.error("hand camera", t);
        }
    }
}
