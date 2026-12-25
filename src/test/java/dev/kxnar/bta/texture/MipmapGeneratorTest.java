package dev.kxnar.bta.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import java.io.ByteArrayOutputStream;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Smaller versions of a texture atlas, against BTA's steps. */
class MipmapGeneratorTest {
    @Test
    void makesTheSamePixelsAsBta() {
        var random = new Random(2026);
        int w = 64, h = 64, levels = 4;
        int[] source = new int[w * h];
        for (int i = 0; i < source.length; i++) {
            int r = random.nextInt(5);
            source[i] = r == 0
                    ? (random.nextInt() & 0x00FFFFFF)
                    : (r == 1
                            ? ((1 + random.nextInt(254)) << 24) | (random.nextInt() & 0xFFFFFF)
                            : (0xFF000000 | random.nextInt()));
        }
        for (boolean smooth : new boolean[] {true, false}) {
            byte[] got = MipmapGenerator.buildPyramid(source, w, h, levels, smooth);
            assertArrayEquals(originalPyramid(source, w, h, levels, smooth), got, "smooth=" + smooth);
        }
    }

    /** From Texture.generateMipmaps. */
    private static byte[] originalPyramid(int[] source, int w, int h, int levels, boolean smooth) {
        int[] data = source.clone();
        for (int level = levels; level > 0; --level) {
            int lod = 1 << level;
            int tx = w / lod, ty = h / lod;
            for (int x = 0; x < tx; ++x)
                for (int y = 0; y < ty; ++y) {
                    Integer opaque = null;
                    search:
                    for (int i = 0; i < lod; ++i)
                        for (int j = 0; j < lod; ++j) {
                            int c = data[w * (y * lod + j) + (x * lod + i)];
                            if ((c >> 24 & 0xFF) > 0) {
                                opaque = c;
                                break search;
                            }
                        }
                    if (opaque == null) continue;
                    int rgb = opaque & 0xFFFFFF;
                    for (int i = 0; i < lod; ++i)
                        for (int j = 0; j < lod; ++j) {
                            int idx = w * (y * lod + j) + (x * lod + i);
                            if ((data[idx] >> 24 & 0xFF) == 0) data[idx] = rgb;
                        }
                }
        }
        var expected = new ByteArrayOutputStream();
        int prevW = w, nw = w, nh = h;
        for (int level = 0; level <= levels; ++level) {
            int[] next = new int[nw * nh];
            for (int y = 0; y < nh; ++y)
                for (int x = 0; x < nw; ++x) {
                    int c;
                    if (level == 0) c = data[w * y + x];
                    else if (smooth) {
                        int x1 = x << 1, y1 = y << 1;
                        c = MipmapGenerator.blendColor(
                                MipmapGenerator.blendColor(data[prevW * y1 + x1], data[prevW * y1 + x1 + 1]),
                                MipmapGenerator.blendColor(
                                        data[prevW * (y1 + 1) + x1], data[prevW * (y1 + 1) + x1 + 1]));
                    } else c = data[prevW * (y << 1) + (x << 1)];
                    next[y * nw + x] = c;
                }
            for (int c : next) {
                expected.write((c >> 16) & 0xFF);
                expected.write((c >> 8) & 0xFF);
                expected.write(c & 0xFF);
                expected.write((c >> 24) & 0xFF);
            }
            data = next;
            prevW = nw;
            nw /= 2;
            nh /= 2;
        }
        return expected.toByteArray();
    }
}
