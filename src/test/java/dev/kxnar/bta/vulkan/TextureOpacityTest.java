package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class TextureOpacityTest {
    private final TextureOpacity texture = new TextureOpacity(4, 4);

    private static void put(TextureOpacity texture, int x, int y, int red, int alpha) {
        var pixel = ByteBuffer.allocate(4).put((byte) red).put((byte) 0).put((byte) 0);
        texture.put(x, y, 1, 1, pixel.put((byte) alpha).flip());
    }

    @Test
    void noticesTheFirstHoleAndTheFirstMistyTexel() {
        put(texture, 0, 0, 0, 255);
        assertTrue(texture.isSolid && texture.isBinary);
        put(texture, 1, 0, 0, 0);
        assertFalse(texture.isSolid);
        assertTrue(texture.isBinary);
        assertTrue(texture.isHole(1, 0));
        put(texture, 2, 0, 0, 100);
        assertFalse(texture.isBinary);
        assertTrue(texture.isBinaryIn(0, 0, .5f, 1));
        assertFalse(texture.isBinaryIn(.5f, 0, 1, 1));
    }

    @Test
    void meshesAreOutdatedOnceASolidTexelGetsAHole() {
        put(texture, 0, 0, 0, 0);
        var atlas = TextureOpacity.ofAtlas(texture, null, null);
        put(texture, 0, 0, 0, 0);
        put(texture, 1, 0, 0, 255);
        assertFalse(atlas.outdated);
        put(texture, 1, 0, 0, 0);
        assertTrue(atlas.outdated);
    }

    @Test
    void meshesAreOutdatedOnceADarkTexelGlows() {
        var glow = new TextureOpacity(4, 4);
        var atlas = TextureOpacity.ofAtlas(texture, glow, null);
        put(glow, 3, 3, 0, 255);
        assertFalse(atlas.outdated);
        put(glow, 3, 3, 9, 255);
        assertTrue(atlas.outdated);
    }
}
