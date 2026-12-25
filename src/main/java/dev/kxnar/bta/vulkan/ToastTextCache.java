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
            Entry entry = entries[i];
            if (entry != null
                    && entry.mesh != null
                    && entry.renderer == current
                    && entry.font == face
                    && entry.epoch == epoch
                    && entry.white == white
                    && entry.constrained == constrained
                    && entry.x == x
                    && entry.y == y
                    && entry.maxWidth == maxWidth
                    && entry.argb == argb
                    && entry.text.contentEquals(chars)) {
                hits++;
                render(entry.mesh);
                return true;
            }
        }
        int idx = cursor++ & (SLOTS - 1);
        Entry entry = entries[idx];
        if (entry == null) entries[idx] = entry = new Entry();
        int vao = entry.mesh == null ? OpenGlOnVulkan.genVertexArrays() : entry.mesh.vao();
        int vbo = entry.mesh == null ? OpenGlOnVulkan.genBuffers() : entry.mesh.vbo();
        current.startDrawingDeferred();
        if (constrained)
            current.renderWidthConstrained(chars, x, y, maxWidth)
                    .setZ(0.0)
                    .setColor(argb)
                    .call();
        else current.render(chars, x, y).setZ(0.0).setColor(argb).call();
        entry.mesh = current.record(vao, vbo);
        entry.renderer = current;
        entry.font = face;
        entry.epoch = epoch;
        entry.white = white;
        entry.x = x;
        entry.y = y;
        entry.maxWidth = maxWidth;
        entry.argb = argb;
        entry.constrained = constrained;
        entry.text = chars.toString();
        misses++;
        render(entry.mesh);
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
