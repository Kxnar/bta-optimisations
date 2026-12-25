package btaoptimisations.vulkan;

import btaoptimisations.mesh.AtlasTransparency;
import btaoptimisations.texture.TexelBits;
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
            int next;
            for (int x = left; x < left + areaWidth; x = next) {
                next = Math.min(left + areaWidth, holes.endOfWord(x, y));
                putPart(x, next, y, pixels, offset);
                offset += (next - x) * 4;
            }
        }
    }

    /**
     * Animated textures bring thousands of texels in every frame. So this collects the bits for up to 64 neighbours, and
     * then stores them at once. See {@link TexelBits} for why {@code 1L << n} works for any n.
     */
    private void putPart(int from, int to, int y, ByteBuffer pixels, int offset) {
        long isHole = 0, isTranslucent = 0, hasRed = 0, hasRedOrGreen = 0;
        int number = holes.number(from, y);
        for (int x = from; x < to; x++, number++, offset += 4) {
            long bit = 1L << number;
            int alpha = pixels.get(offset + 3) & 255;
            if (alpha != 255) {
                isHole |= bit;
                if (alpha != 0) isTranslucent |= bit;
            }
            if (pixels.get(offset) != 0) hasRed |= bit;
            if (pixels.get(offset + 1) != 0) hasRedOrGreen |= bit;
        }
        hasRedOrGreen |= hasRed;

        isSolid &= isHole == 0;
        isBinary &= isTranslucent == 0;
        holes.replace(from, to, y, isHole);
        translucent.replace(from, to, y, isTranslucent);
        red.replace(from, to, y, hasRed);
        redOrGreen.replace(from, to, y, hasRedOrGreen);
        if (reliance != null && reliance.actual.hasOthersThan(reliance.expected, from, y)) {
            reliance.description.outdated = true;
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
