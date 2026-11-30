import java.lang.reflect.Method;

/** 1.8.12: helpers of the red dot check (pixel compare, magenta marker, how many checks run). */
public class PipDiagTests {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL " + name); }
    }

    public static void main(String[] a) throws Exception {
        Class<?> c = Class.forName("t3gunworks.ads.Pip");
        Method close = c.getDeclaredMethod("close", int[].class, int[].class);
        Method magenta = c.getDeclaredMethod("isMagenta", int[].class);
        close.setAccessible(true);
        magenta.setAccessible(true);

        check("same colour", (Boolean) close.invoke(null, new int[]{71, 73, 76}, new int[]{69, 78, 84}));
        check("TAA wobble 12 levels", (Boolean) close.invoke(null, new int[]{100, 100, 100}, new int[]{112, 88, 100}));
        check("sky vs glass differs", !(Boolean) close.invoke(null, new int[]{130, 170, 220}, new int[]{71, 73, 76}));
        check("13 levels differs", !(Boolean) close.invoke(null, new int[]{100, 100, 100}, new int[]{113, 100, 100}));

        check("pure magenta", (Boolean) magenta.invoke(null, new int[]{255, 0, 255}));
        check("magenta after 8-bit rounding", (Boolean) magenta.invoke(null, new int[]{247, 6, 250}));
        check("grey is not magenta", !(Boolean) magenta.invoke(null, new int[]{71, 73, 76}));
        check("red dot is not magenta", !(Boolean) magenta.invoke(null, new int[]{255, 0, 40}));
        check("pink wall is not magenta", !(Boolean) magenta.invoke(null, new int[]{230, 60, 200}));

        java.lang.reflect.Field max = c.getDeclaredField("REFLEX_DIAG_MAX");
        java.lang.reflect.Field gap = c.getDeclaredField("REFLEX_DIAG_GAP_MS");
        max.setAccessible(true);
        gap.setAccessible(true);
        check("at most 3 checks", max.getInt(null) == 3);
        check("checks 4 s apart", gap.getLong(null) == 4000L);
        Method due = c.getDeclaredMethod("reflexDiagDue");
        due.setAccessible(true);
        check("first check is due", (Boolean) due.invoke(null));

        // 1.8.13: polygon signed distance, same formula as the composite shader
        Method sd = c.getDeclaredMethod("polySd", float[].class, int.class, float.class, float.class);
        sd.setAccessible(true);
        float[] sq = {0, 0, 10, 0, 10, 10, 0, 10};               // counter-clockwise, y up
        check("centre inside square", (Float) sd.invoke(null, sq, 4, 5f, 5f) < 0f);
        check("centre 5 px inside", Math.abs((Float) sd.invoke(null, sq, 4, 5f, 5f) + 5f) < 1e-4f);
        check("point outside square", (Float) sd.invoke(null, sq, 4, 15f, 5f) > 0f);
        float[] cw = {0, 0, 0, 10, 10, 10, 10, 0};               // clockwise: the shader would discard the inside
        check("clockwise outline leaves out the centre", (Float) sd.invoke(null, cw, 4, 5f, 5f) > 0f);
        float[] notch = {0, 0, 10, 0, 10, 10, 6, 10, 5, 2, 4, 10, 0, 10};   // deep notch reaching the centre
        check("concave notch leaves out the centre", (Float) sd.invoke(null, notch, 7, 5f, 5f) > 0f);

        System.out.println("PipDiagTests: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
