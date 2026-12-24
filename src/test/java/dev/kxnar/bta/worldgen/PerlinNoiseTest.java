package dev.kxnar.bta.worldgen;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Field;
import java.util.Random;
import net.minecraft.core.world.noise.ImprovedPerlinNoise;
import org.junit.jupiter.api.Test;

/** Our noise against BTA's, bit for bit. */
class PerlinNoiseTest {
    @Test
    void addsTheSameNoiseAsBta() throws Exception {
        Field permutation = ImprovedPerlinNoise.class.getDeclaredField("p");
        permutation.setAccessible(true);
        for (var type : ImprovedPerlinNoise.LegacyNoiseType.values()) {
            var original = new ImprovedPerlinNoise(new Random(777L + type.ordinal()), type);
            int[] p = (int[]) permutation.get(original);
            double[][] coords = {
                {0, 0, 0},
                {-17.25, 3.5, 42.125},
                {109.0134, -256.7, -0.001},
                {123456.78, 64.0, -98765.43},
                {-32000000, 0, 32000000},
                {68719476736.0, -68719476736.0, -68719476800.0}
            };
            int[][] dims = {{1, 1, 1}, {16, 1, 16}, {16, 16, 1}, {5, 33, 5}, {5, 17, 5}};
            for (double[] c : coords) {
                for (int[] d : dims)
                    for (double scale : new double[] {0.03125, 0.0, -0.625, 1, 128, 684.412}) {
                        int n = d[0] * d[1] * d[2];
                        double[] expected = new double[n];
                        double[] actual = new double[n];
                        var random = new Random(13);
                        for (int i = 0; i < n; i++) expected[i] = actual[i] = random.nextDouble() - 0.5;
                        original.addRegion(expected, c[0], c[1], c[2], d[0], d[1], d[2], scale, 2 * scale, scale, 1.5);
                        PerlinNoise.addRegion(
                                p,
                                original.xo,
                                original.yo,
                                original.zo,
                                type.handleEdgeCaseY,
                                type.handleEdgeCaseZ,
                                type.doFarLands,
                                actual,
                                c[0],
                                c[1],
                                c[2],
                                d[0],
                                d[1],
                                d[2],
                                scale,
                                2 * scale,
                                scale,
                                1.5);
                        for (int i = 0; i < n; i++) {
                            if (Double.doubleToRawLongBits(expected[i]) != Double.doubleToRawLongBits(actual[i])) {
                                fail("Perlin drift type=" + type + " i=" + i + " expected=" + expected[i] + " actual="
                                        + actual[i]);
                            }
                        }
                    }
            }
        }
    }

    private static double gradient(int hash, double x, double y, double z) {
        int h = hash & 15;
        double u = h < 8 ? x : y, v = h < 4 ? y : h == 12 || h == 14 ? x : z;
        return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    private static double lerp(double t, double a, double b) {
        return a + t * (b - a);
    }

    @Test
    void matchesBtasStepsForEverySample() {
        samples(new Random(9));
    }

    private static int[] randomPermutation(Random random) {
        int[] p = new int[512];
        for (int i = 0; i < 256; i++) p[i] = p[i + 256] = random.nextInt(256);
        return p;
    }

    /** Noise of all three shapes that BTA asks for: a volume, a map, and a side view. */
    private static void samples(Random random) {
        int[] p = randomPermutation(random);
        for (int round = 0; round < 900; round++) {
            int shape = round % 3;
            double xo = random.nextDouble() * 256, yo = random.nextDouble() * 256, zo = random.nextDouble() * 256;
            double scale = (round % 2 == 0 ? 684.412 : 1) / (1 << random.nextInt(12)),
                    amplitude = 1 << random.nextInt(9);
            double x = random.nextInt(200000) - 100000, y = random.nextInt(20), z = random.nextInt(200000) - 100000;
            int wide = shape == 0 ? 5 : 16,
                    high = shape == 0 ? 33 : shape == 1 ? 1 : 16,
                    deep = shape == 0 ? 5 : shape == 1 ? 16 : 1;
            var made = PerlinNoise.addRegion(
                    p,
                    xo,
                    yo,
                    zo,
                    true,
                    true,
                    round % 5 == 0,
                    null,
                    x,
                    y,
                    z,
                    wide,
                    high,
                    deep,
                    scale,
                    scale,
                    scale,
                    amplitude);
            int i = 0;
            for (int xi = 0; xi < wide; xi++)
                for (int zi = 0; zi < (shape == 2 ? high : deep); zi++) {
                    double xx = (x + xi) * scale + xo, zz = ((shape == 2 ? y : z) + zi) * scale + zo;
                    int cx = (int) Math.floor(xx) & 255, cz = (int) Math.floor(zz) & 255;
                    xx -= Math.floor(xx);
                    zz -= Math.floor(zz);
                    double u = fade(xx), w = fade(zz), kept = 0;
                    if (shape != 0) {
                        int a = p[p[cx]] + cz, b = p[p[cx + 1]] + cz;
                        double value = lerp(
                                w,
                                lerp(u, gradient(p[a], xx, 0, zz), gradient(p[b], xx - 1, 0, zz)),
                                lerp(u, gradient(p[a + 1], xx, 0, zz - 1), gradient(p[b + 1], xx - 1, 0, zz - 1)));
                        assertTrue(made[i++] == value * amplitude);
                        continue;
                    }
                    int last = -1;
                    for (int yi = 0; yi < high; yi++, i++) {
                        double yy = (y + yi) * scale + yo;
                        int cy = (int) Math.floor(yy) & 255;
                        yy -= Math.floor(yy);
                        if (cy != last) kept = yy;
                        last = cy;
                        double v = fade(yy);
                        double[] side = new double[4];
                        for (int k = 0; k < 4; k++) {
                            int a = p[p[cx] + cy + (k & 1)] + cz + (k >> 1),
                                    b = p[p[cx + 1] + cy + (k & 1)] + cz + (k >> 1);
                            side[k] = lerp(
                                    u,
                                    gradient(p[a], xx, kept - (k & 1), zz - (k >> 1)),
                                    gradient(p[b], xx - 1, kept - (k & 1), zz - (k >> 1)));
                        }
                        double value = lerp(w, lerp(v, side[0], side[1]), lerp(v, side[2], side[3]));
                        assertTrue(made[i] == value * amplitude);
                    }
                }
        }
    }

    /** With a choice between two noises, one is only worked out where the other does not decide. */
    @Test
    void leavesOutOnlyWhatIsNotUsed() {
        var random = new Random(9);
        int[] p = randomPermutation(random);
        for (double scale : new double[] {684.412, 20, 1.3, 0.04}) {
            var main = new double[5 * 33 * 5];
            for (int i = 0; i < main.length; i++) main[i] = random.nextGaussian() * 20;
            var all = PerlinNoise.addRegion(
                    p, 3.1, 4.7, 5.9, false, false, false, null, 40, 0, -72, 5, 33, 5, scale, scale, scale, 2);
            PerlinNoise.choose(main);
            for (boolean high : new boolean[] {false, true}) {
                PerlinNoise.only(high);
                var some = PerlinNoise.addRegion(
                        p, 3.1, 4.7, 5.9, false, false, false, null, 40, 0, -72, 5, 33, 5, scale, scale, scale, 2);
                PerlinNoise.all();
                int left = 0;
                for (int i = 0; i < main.length; i++) {
                    double mix = (main[i] / 10.0 + 1.0) / 2.0;
                    if (high ? mix >= 0 : mix <= 1)
                        assertTrue(Double.doubleToRawLongBits(some[i]) == Double.doubleToRawLongBits(all[i]));
                    else left++;
                }
                assertTrue(left > 100);
            }
        }
    }
}
