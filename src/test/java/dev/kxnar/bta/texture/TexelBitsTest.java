package dev.kxnar.bta.texture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class TexelBitsTest {
    @Test
    void setsAndClears() {
        var bits = new TexelBits(100, 3);
        assertFalse(bits.get(99, 2));
        bits.set(99, 2, true);
        assertTrue(bits.get(99, 2));
        assertFalse(bits.get(98, 2));
        bits.set(99, 2, false);
        assertFalse(bits.get(99, 2));
    }

    @Test
    void aCopyStaysAsItIs() {
        var bits = new TexelBits(8, 8);
        bits.set(1, 1, true);
        var copy = bits.copy();
        bits.set(1, 1, false);
        assertTrue(copy.get(1, 1));
    }

    @Test
    void searchesAreas() {
        int width = 200, height = 20;
        var random = new Random(3);
        for (int run = 0; run < 2000; run++) {
            var bits = new TexelBits(width, height);
            int x = random.nextInt(width), y = random.nextInt(height);
            bits.set(x, y, true);
            int left = random.nextInt(width), right = left + 1 + random.nextInt(width - left);
            int top = random.nextInt(height), bottom = top + 1 + random.nextInt(height - top);
            boolean isInside = x >= left && x < right && y >= top && y < bottom;
            assertEquals(
                    isInside,
                    bits.anyIn(
                            left / (float) width,
                            top / (float) height,
                            right / (float) width,
                            bottom / (float) height));
        }
    }

    @Test
    void anythingCanBeOutsideOfThePicture() {
        var bits = new TexelBits(16, 16);
        assertFalse(bits.anyIn(0, 0, 2, 1), "nothing is set anywhere");
        bits.set(0, 0, true);
        assertTrue(bits.anyIn(.5f, .5f, 1.5f, 1), "a texture can repeat");
        assertTrue(bits.anyIn(Float.NaN, 0, 1, 1));
    }
}
