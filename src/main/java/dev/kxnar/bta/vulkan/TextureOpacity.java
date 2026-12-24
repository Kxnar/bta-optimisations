package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.mesh.AtlasTransparency;
import dev.kxnar.bta.texture.TexelBits;
import java.nio.ByteBuffer;

/**
 * What is known about the first level of a texture, kept up to date with every upload. Shaders can do without a test
 * or a blend if there is nothing in between solid and empty.
 */
final class TextureOpacity {
    private final int width, height;
    private final TexelBits holes, translucent;
    /** Where the red channel is not 0, and where red or green is not. BTA's colour masks and glow use these channels. */
    private final TexelBits red, redOrGreen;

    /** Whether every alpha that was ever uploaded is 0 or 1, and whether all of them are 1. */
    boolean isBinary = true, isSolid = true;

    /** Meshes that rely on some texels to stay without holes, glow or mask. */
    private Reliance reliance;

    private record Reliance(TexelBits actual, TexelBits expected, AtlasTransparency description) {}

    TextureOpacity(int width, int height) {
        this.width = width;
        this.height = height;
        holes = new TexelBits(width, height);
        translucent = new TexelBits(width, height);
        red = new TexelBits(width, height);
        redOrGreen = new TexelBits(width, height);
    }

    /** @param pixels red, green, blue and alpha, one byte each */
    void put(int left, int top, int areaWidth, int areaHeight, ByteBuffer pixels) {
        int offset = pixels.position();
        for (int y = top; y < top + areaHeight; y++) {
            for (int x = left; x < left + areaWidth; x++, offset += 4) {
                int alpha = pixels.get(offset + 3) & 255;
                boolean hasRed = pixels.get(offset) != 0;
                isSolid &= alpha == 255;
                isBinary &= alpha == 255 || alpha == 0;
                holes.set(x, y, alpha != 255);
                translucent.set(x, y, alpha != 255 && alpha != 0);
                red.set(x, y, hasRed);
                redOrGreen.set(x, y, hasRed || pixels.get(offset + 1) != 0);
                if (reliance != null && reliance.actual.get(x, y) && !reliance.expected.get(x, y)) {
                    reliance.description.outdated = true;
                }
            }
        }
    }

    /**
     * Describes the block atlas as it is now.
     * @param glow,mask the layers for emissive textures and colour masks, or null if they are not known
     */
    static AtlasTransparency ofAtlas(TextureOpacity colour, TextureOpacity glow, TextureOpacity mask) {
        var atlas = new AtlasTransparency(
                colour.holes.copy(),
                colour.hasSizeOf(glow) ? glow.redOrGreen.copy() : colour.allTexels(),
                colour.hasSizeOf(mask) ? mask.red.copy() : colour.allTexels());
        colour.reliance = new Reliance(colour.holes, atlas.holes, atlas);
        if (colour.hasSizeOf(glow)) glow.reliance = new Reliance(glow.redOrGreen, atlas.glow, atlas);
        if (colour.hasSizeOf(mask)) mask.reliance = new Reliance(mask.red, atlas.mask, atlas);
        return atlas;
    }

    private boolean hasSizeOf(TextureOpacity other) {
        return other != null && other.width == width && other.height == height;
    }

    private TexelBits allTexels() {
        var bits = new TexelBits(width, height);
        bits.fill();
        return bits;
    }

    boolean isHole(int x, int y) {
        return holes.get(x, y);
    }

    /** Whether every alpha in this part is 0 or 1. */
    boolean isBinaryIn(float u0, float v0, float u1, float v1) {
        return !translucent.anyIn(u0, v0, u1, v1);
    }
}
