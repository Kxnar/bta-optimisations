package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.ui.TextWidthCache;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.font.Font;
import net.minecraft.client.render.font.FontRenderer;
import net.minecraft.client.render.font.FontRendererDefault;
import net.minecraft.client.render.font.Fonts;
import net.minecraft.client.render.renderer.BlendFactor;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.State;
import net.minecraft.client.render.tessellator.TessellatorFont;
import net.minecraft.client.util.helper.Colors;

/** One retained glyph mesh for the live info panel. The text producers run
 * every frame. Compare every character, layout input and colour before reuse. */
public final class HudTextCache {
    private static final int MAX = 16;
    private final String[] content = new String[MAX];
    private final int[] argb = new int[MAX];
    private FontRenderer renderer;
    private Font font;
    private Object horizontal, vertical;
    private int left, top, width, height, lines, white;
    private long epoch;
    private TessellatorFont.FontRenderBuffer mesh;
    private boolean enabled, record;
    static long hits, misses;

    public void start(FontRenderer current) {
        Font face = current.getFont();
        enabled = current.getClass() == FontRendererDefault.class
                && ((FontRendererDefault) current).fallbackFont == Fonts.UNICODE
                && (face == Fonts.DEFAULT || face == Fonts.MONOSPACE || face == Fonts.UNICODE);
        if (renderer != current || font != face) {
            release();
            renderer = current;
            font = face;
        }
        record = false;
    }

    public boolean prepare(StringBuilder[] strings, int[] colors, int n, int x, int y, int w, int h) {
        enabled &= n > 0 && n <= MAX;
        var hAlign = GameSettings.HORIZONTAL_INFO_TEXT_ALIGNMENT.value;
        var vAlign = GameSettings.VERTICAL_INFO_TEXT_ALIGNMENT.value;
        int rgb = Colors.allChatColors[15].value;
        long revision = TextWidthCache.generation();
        boolean same = mesh != null
                && epoch == revision
                && white == rgb
                && horizontal == hAlign
                && vertical == vAlign
                && x == left
                && y == top
                && w == width
                && h == height
                && n == lines;
        for (int i = 0; enabled && i < n; i++) {
            StringBuilder line = strings[i];
            if (line.length() > 256) {
                enabled = false;
                break;
            }
            // The version uses white. Obfuscated and other formatted lines
            // must rebuild through the live renderer, including its RNG.
            for (int j = 0; j < line.length(); j++)
                if (line.charAt(j) == '\u00a7' && (++j == line.length() || line.charAt(j) != 'f')) {
                    enabled = false;
                    break;
                }
            if (same && (argb[i] != colors[i] || !content[i].contentEquals(line))) same = false;
        }
        if (enabled && same) {
            hits++;
            return false;
        }
        renderer.startDrawingDeferred();
        if (!enabled) return true;
        record = true;
        horizontal = hAlign;
        vertical = vAlign;
        white = rgb;
        epoch = revision;
        left = x;
        top = y;
        width = w;
        height = h;
        lines = n;
        for (int i = 0; i < n; i++) {
            if (content[i] == null || !content[i].contentEquals(strings[i])) content[i] = strings[i].toString();
            argb[i] = colors[i];
        }
        return true;
    }

    public void render(FontRenderer current, double z) {
        if (!enabled) {
            current.draw(z);
            return;
        }
        if (record) {
            int vao = mesh == null ? OpenGlOnVulkan.genVertexArrays() : mesh.vao();
            int vbo = mesh == null ? OpenGlOnVulkan.genBuffers() : mesh.vbo();
            mesh = current.record(vao, vbo);
            misses++;
        }
        GLRenderer.pushFrame();
        GLRenderer.enableState(State.BLEND);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
        mesh.render();
        GLRenderer.popFrame();
    }

    private void release() {
        if (mesh != null) mesh.delete();
        mesh = null;
    }
}
