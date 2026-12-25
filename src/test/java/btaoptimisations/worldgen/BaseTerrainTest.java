package btaoptimisations.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The first blocks of a column, against BTA's loops. */
class BaseTerrainTest {
    @Test
    void evenDensityFillsWholeSections() {
        for (int height : new int[] {128, 256}) {
            var layout = new BaseTerrain.Layout(-534, 108, 0, height, height / 2, 9, 1, 7);
            var density = new double[25 * (height / 8 + 1)];
            for (double d : new double[] {-1, -0.0, 0.0, Double.MIN_VALUE, 1}) {
                Arrays.fill(density, d);
                var layers = new BaseTerrain(layout, density);
                var random = new Random(-534L * 341873128712L + 108L * 132897987541L);
                int[] counts = new int[16];
                for (int bx = 0; bx < 16; bx += 4)
                    for (int bz = 0; bz < 16; bz += 4)
                        for (int y = 0; y < height; y++)
                            for (int x = bx; x < bx + 4; x++)
                                for (int z = bz; z < bz + 4; z++) {
                                    int id = y <= random.nextInt(5) ? 7 : d > 0 ? 1 : y < height / 2 ? 9 : 0;
                                    var cells = layers.blocks[y >> 4];
                                    assertTrue(id == (cells == null ? 0 : cells[(y % 16) * 256 + z * 16 + x]));
                                    if (id != 0) counts[y >> 4]++;
                                }
                assertArrayEquals(layers.counts, counts);
                for (int i = 0; i < 16; i++) assertTrue((layers.blocks[i] == null) == (counts[i] == 0));
            }
        }
    }

    /** BTA's interpolation, one block at a time. */
    @Test
    void interpolatesLikeBta() {
        var random = new Random(5);
        for (int round = 0; round < 60; round++) {
            int height = round % 2 == 0 ? 128 : 256,
                    stride = height / 8 + 1,
                    cx = random.nextInt(4000) - 2000,
                    cz = random.nextInt(4000) - 2000;
            var layout = new BaseTerrain.Layout(cx, cz, 0, height, height / 2, 9, 1, 7);
            var density = new double[25 * stride];
            double wide = round % 3 == 0 ? 1e-7 : round % 3 == 1 ? 1 : 200;
            for (int x = 0; x < 5; x++)
                for (int z = 0; z < 5; z++)
                    for (int y = 0; y < stride; y++)
                        density[(x * 5 + z) * stride + y] = (height / 16.0 - y + random.nextGaussian() * 3)
                                * wide
                                * (random.nextInt(9) == 0 ? 0 : 1);
            var made = new BaseTerrain(layout, density);
            var serial = new Random(cx * 341873128712L + cz * 132897987541L);
            int[] counts = new int[16];
            for (int bx = 0; bx < 4; bx++)
                for (int bz = 0; bz < 4; bz++)
                    for (int by = 0; by < stride - 1; by++) {
                        int k = (bx * 5 + bz) * stride + by;
                        double a = density[k],
                                b = density[k + stride],
                                c = density[k + 5 * stride],
                                d = density[k + 6 * stride];
                        double sa = (density[k + 1] - a) * 0.125, sb = (density[k + stride + 1] - b) * 0.125;
                        double sc = (density[k + 5 * stride + 1] - c) * 0.125,
                                sd = (density[k + 6 * stride + 1] - d) * 0.125;
                        for (int y = by * 8; y < by * 8 + 8; y++) {
                            double from = a, to = b;
                            for (int x = bx * 4; x < bx * 4 + 4; x++) {
                                double value = from, step = (to - from) * 0.25;
                                for (int z = bz * 4; z < bz * 4 + 4; z++, value += step) {
                                    int id = y <= serial.nextInt(5) ? 7 : value > 0 ? 1 : y < height / 2 ? 9 : 0;
                                    var section = made.blocks[y >> 4];
                                    assertTrue(id == (section == null ? 0 : section[(y & 15) << 8 | z << 4 | x]));
                                    if (id != 0) counts[y >> 4]++;
                                }
                                from += (c - a) * 0.25;
                                to += (d - b) * 0.25;
                            }
                            a += sa;
                            b += sb;
                            c += sc;
                            d += sd;
                        }
                    }
            assertArrayEquals(counts, made.counts);
        }
    }
}
