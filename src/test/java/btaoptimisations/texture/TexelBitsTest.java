package btaoptimisations.texture;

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
    void replacesManyAtOnce() {
        int width = 100, height = 5;
        var random = new Random(4);
        var bits = new TexelBits(width, height);
        var expected = new boolean[width][height];
        for (int run = 0; run < 2000; run++) {
            int y = random.nextInt(height), from = random.nextInt(width);
            int to = Math.min(width, bits.endOfWord(from, y));
            long word = 0;
            for (int x = from; x < to; x++) {
                expected[x][y] = random.nextInt(3) == 0;
                if (expected[x][y]) word |= 1L << bits.number(x, y);
            }
            bits.replace(from, to, y, word);
        }
        for (int x = 0; x < width; x++)
            for (int y = 0; y < height; y++) assertEquals(expected[x][y], bits.get(x, y), x + " " + y);
    }

    @Test
    void noticesOthers() {
        var bits = new TexelBits(100, 2);
        var expected = new TexelBits(100, 2);
        assertFalse(bits.hasOthersThan(expected, 0, 0));
        bits.set(70, 0, true);
        assertTrue(bits.hasOthersThan(expected, 64, 0), "the same word");
        assertFalse(bits.hasOthersThan(expected, 0, 0), "another word");
        expected.set(70, 0, true);
        expected.set(71, 0, true);
        assertFalse(bits.hasOthersThan(expected, 64, 0), "more than there is does not matter");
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
