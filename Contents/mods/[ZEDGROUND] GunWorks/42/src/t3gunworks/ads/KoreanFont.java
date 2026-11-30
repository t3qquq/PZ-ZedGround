package t3gunworks.ads;

import imgui.ImFont;
import imgui.ImFontAtlas;
import imgui.ImFontConfig;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.lwjgl.system.MemoryUtil;

/**
 * Korean glyphs for Viewpoint's settings window (ImGui). Viewpoint loads only its Roboto font, which has no Hangul,
 * so Korean texts of the GunWorks page would show as "?". After Viewpoint adds Roboto to the font atlas this merges
 * a Hangul font (KS X 1001 syllables, bundled in this jar) into it at the same size. Only when the game language is
 * Korean. Hooked from AdsPatches (ImFontAtlas.addFontFromFileTTF).
 */
public final class KoreanFont {
    private static final String RESOURCE = "/gunworks/NotoSansKR-GunWorks.ttf";
    private static final String BASE_FONT = "Roboto-Medium.ttf";
    /** ImWchar16 pairs, 0-terminated: Hangul syllables, CJK punctuation, general punctuation, arrows. */
    private static final short[] RANGES = {
        (short) 0xAC00, (short) 0xD7A3, (short) 0x3000, (short) 0x303F, (short) 0x2010, (short) 0x2027,
        (short) 0x2190, (short) 0x21FF, (short) 0x25A0, (short) 0x25FF, 0
    };
    private static long rangesPtr;
    private static Path file;
    private static boolean failed;
    private static boolean logged;
    private static int merged;

    private KoreanFont() {}

    /** Advice entry (OnExit of ImFontAtlas.addFontFromFileTTF). Never throws. */
    public static void afterAdd(ImFontAtlas atlas, String path, float size, ImFont added) {
        if (failed || atlas == null || path == null || !path.endsWith(BASE_FONT)) return;
        if (added == null || !added.isValidPtr()) return;
        ImFontConfig cfg = null;
        try {
            if (!korean()) return;
            Path ttf = fontFile();
            if (ttf == null) return;
            long ranges = ranges();
            cfg = new ImFontConfig();
            if (!layoutMatches(cfg)) {
                fail("ImFontConfig layout differs from the expected one (imgui-java update?)");
                return;
            }
            cfg.setMergeMode(true);
            cfg.setOversampleH(2);
            cfg.setOversampleV(1);
            MemoryUtil.memPutAddress(cfg.ptr + 56, ranges);
            ImFont f = atlas.addFontFromFileTTF(ttf.toString(), size, cfg);
            if (f == null || !f.isValidPtr()) {
                fail("could not load " + ttf + " at " + size + " px");
                return;
            }
            merged++;
            if (!logged) {
                logged = true;
                Log.info("Korean font merged into Viewpoint's font atlas (" + ttf.getFileName() + ", " + size + " px)");
            }
        } catch (Throwable t) {
            fail("merge failed: " + t);
        } finally {
            if (cfg != null) {
                try {
                    cfg.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static int mergedCount() {
        return merged;
    }

    private static boolean korean() {
        try {
            return "KO".equals(zombie.core.Translator.getLanguage().name());
        } catch (Throwable t) {
            return false;
        }
    }

    private static void fail(String why) {
        failed = true;
        Log.warn("Korean font not added: " + why + ". Korean texts of the GunWorks settings page may show as '?'.");
    }

    /** Native copy of the range table; kept for the whole run (the atlas reads it when it builds). */
    private static synchronized long ranges() {
        if (rangesPtr == 0L) {
            java.nio.ByteBuffer b = MemoryUtil.memAlloc(RANGES.length * 2);
            for (short s : RANGES) b.putShort(s);
            rangesPtr = MemoryUtil.memAddress(b);
        }
        return rangesPtr;
    }

    private static synchronized Path fontFile() {
        if (file != null) return file;
        try (InputStream in = KoreanFont.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                fail(RESOURCE + " missing in the jar");
                return null;
            }
            byte[] data = in.readAllBytes();
            Path p = Path.of(System.getProperty("java.io.tmpdir"), "gunworks-NotoSansKR-" + data.length + ".ttf");
            if (!Files.isRegularFile(p) || Files.size(p) != data.length) {
                Path tmp = p.resolveSibling(p.getFileName() + ".part");
                Files.write(tmp, data);
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
            }
            file = p;
        } catch (Throwable t) {
            fail("font file not written: " + t);
        }
        return file;
    }

    /** The native GlyphRanges pointer sits at byte 56 of ImFontConfig; check the layout through two public setters first. */
    private static boolean layoutMatches(ImFontConfig c) {
        try {
            c.setOversampleH(3);
            c.setOversampleV(5);
            c.setGlyphOffset(1.25f, 2.5f);
            boolean ok = MemoryUtil.memGetInt(c.ptr + 24) == 3 && MemoryUtil.memGetInt(c.ptr + 28) == 5
                && MemoryUtil.memGetFloat(c.ptr + 44) == 1.25f && MemoryUtil.memGetFloat(c.ptr + 48) == 2.5f
                && MemoryUtil.memGetAddress(c.ptr + 56) == 0L;
            c.setGlyphOffset(0f, 0f);
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }
}
