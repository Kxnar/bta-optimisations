package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.ui.TextWidthCache;
import net.minecraft.client.render.font.Font;
import net.minecraft.client.render.font.FontRenderer;
import net.minecraft.client.render.font.FontRendererDefault;
import net.minecraft.client.render.font.Fonts;
import net.minecraft.client.render.renderer.BlendFactor;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.State;
import net.minecraft.client.render.tessellator.TessellatorFont;
import net.minecraft.client.util.helper.Colors;

/** Retained glyph meshes for active toasts. Rebuilds only when text, layout or font state changes. */
public final class ToastTextCache {
    private static final int SLOTS = 8;

    private static final class Entry {
        FontRenderer renderer;
        Font font;
        long epoch;
        int white, x, y, maxWidth, argb;
        boolean constrained;
        String text;
        TessellatorFont.FontRenderBuffer mesh;
    }

    private final Entry[] entries = new Entry[SLOTS];
    private int cursor;
    static long hits, misses;

    public boolean draw(
            FontRenderer current, CharSequence chars, int x, int y, int maxWidth, int argb, boolean constrained) {
        if (chars == null || chars.length() > 256) return false;
        Font face = current.getFont();
        if (current.getClass() != FontRendererDefault.class
                || ((FontRendererDefault) current).fallbackFont != Fonts.UNICODE
                || (face != Fonts.DEFAULT && face != Fonts.MONOSPACE && face != Fonts.UNICODE)) return false;
        for (int i = 0, n = chars.length(); i < n; i++)
            if (chars.charAt(i) == '\u00a7' && (++i == n || chars.charAt(i) != 'f')) return false;
        long epoch = TextWidthCache.generation();
        int white = Colors.allChatColors[15].value;
        for (int i = 0; i < SLOTS; i++) {
            Entry e = entries[i];
            if (e != null
                    && e.mesh != null
                    && e.renderer == current
                    && e.font == face
                    && e.epoch == epoch
                    && e.white == white
                    && e.constrained == constrained
                    && e.x == x
                    && e.y == y
                    && e.maxWidth == maxWidth
                    && e.argb == argb
                    && e.text.contentEquals(chars)) {
                hits++;
                render(e.mesh);
                return true;
            }
        }
        int idx = cursor++ & (SLOTS - 1);
        Entry e = entries[idx];
        if (e == null) entries[idx] = e = new Entry();
        int vao = e.mesh == null ? OpenGlOnVulkan.genVertexArrays() : e.mesh.vao();
        int vbo = e.mesh == null ? OpenGlOnVulkan.genBuffers() : e.mesh.vbo();
        current.startDrawingDeferred();
        if (constrained)
            current.renderWidthConstrained(chars, x, y, maxWidth)
                    .setZ(0.0)
                    .setColor(argb)
                    .call();
        else current.render(chars, x, y).setZ(0.0).setColor(argb).call();
        e.mesh = current.record(vao, vbo);
        e.renderer = current;
        e.font = face;
        e.epoch = epoch;
        e.white = white;
        e.x = x;
        e.y = y;
        e.maxWidth = maxWidth;
        e.argb = argb;
        e.constrained = constrained;
        e.text = chars.toString();
        misses++;
        render(e.mesh);
        return true;
    }

    private static void render(TessellatorFont.FontRenderBuffer mesh) {
        GLRenderer.pushFrame();
        GLRenderer.enableState(State.BLEND);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
        mesh.render();
        GLRenderer.popFrame();
    }
}
