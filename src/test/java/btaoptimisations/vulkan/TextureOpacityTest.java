package btaoptimisations.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.Random;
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
    void aLargeUploadIsTheSameAsManySmallOnes() {
        var random = new Random(5);
        var atOnce = new TextureOpacity(150, 20);
        var oneByOne = new TextureOpacity(150, 20);
        for (int run = 0; run < 200; run++) {
            int x = random.nextInt(150), y = random.nextInt(20);
            int width = 1 + random.nextInt(150 - x), height = 1 + random.nextInt(20 - y);
            var pixels = ByteBuffer.allocate(width * height * 4);
            for (int i = 0; i < width * height; i++) {
                int alpha = new int[] {0, 100, 255}[random.nextInt(3)];
                pixels.put(i * 4 + 3, (byte) alpha);
                put(oneByOne, x + i % width, y + i / width, 0, alpha);
            }
            atOnce.put(x, y, width, height, pixels);
        }
        for (int x = 0; x < 150; x++)
            for (int y = 0; y < 20; y++) {
                assertEquals(oneByOne.isHole(x, y), atOnce.isHole(x, y));
                float left = x / 150f, top = y / 20f, right = (x + 1) / 150f, bottom = (y + 1) / 20f;
                assertEquals(
                        oneByOne.isBinaryIn(left, top, right, bottom), atOnce.isBinaryIn(left, top, right, bottom));
            }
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
