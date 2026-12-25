package dev.kxnar.bta.ui;

import dev.kxnar.bta.pacing.TickSlicer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.render.font.Font;
import net.minecraft.client.render.font.FontRenderer;
import net.minecraft.client.render.font.FontRendererDefault;
import net.minecraft.client.render.font.Fonts;

/** One renderer's most recent short, immutable strings. Never retain arbitrary fonts or layout buffers. */
public final class TextWidthCache {
    private static final AtomicLong GENERATION = new AtomicLong();
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private final Thread owner = Thread.currentThread();
    private final String[] keys = new String[256];
    private final Font[] fonts = new Font[256];
    private final double[] widths = new double[256];
    private long generation;
    private int checks;

    public static long generation() {
        return GENERATION.get();
    }

    public static void invalidate() {
        GENERATION.incrementAndGet();
    }

    public double measure(FontRenderer renderer, Font font, CharSequence text) {
        if (TickSlicer.logicalThread() != owner
                || renderer.getClass() != FontRendererDefault.class
                || !(text instanceof String key)
                || key.length() < 4
                || key.length() > 128
                || (font != Fonts.DEFAULT && font != Fonts.MONOSPACE && font != Fonts.UNICODE)
                || ((FontRendererDefault) renderer).fallbackFont != Fonts.UNICODE)
            return renderer.stringWidthDouble(font, text);
        long now = GENERATION.get();
        if (generation != now) {
            Arrays.fill(keys, null);
            generation = now;
        }
        int hash = key.hashCode();
        int slot = (hash ^ hash >>> 16 ^ (font == Fonts.DEFAULT ? 0 : font == Fonts.MONOSPACE ? 83 : 151)) & 255;
        if (font == fonts[slot] && key.equals(keys[slot])) {
            double cached = widths[slot];
            if (AUDIT) {
                if (cached != renderer.stringWidthDouble(font, key)) throw new AssertionError("font width drift");
                if (++checks == 256) System.out.println("AUDIT exact text widths=256");
            }
            return cached;
        }
        double result = renderer.stringWidthDouble(font, key);
        if (GENERATION.get() == now) {
            keys[slot] = key;
            fonts[slot] = font;
            widths[slot] = result;
        }
        return result;
    }
}
