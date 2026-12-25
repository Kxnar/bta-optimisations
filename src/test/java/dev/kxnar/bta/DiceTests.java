package dev.kxnar.bta;

import dev.kxnar.bta.worldgen.BaseTerrain;
import dev.kxnar.bta.worldgen.PerlinNoise;
import dev.kxnar.bta.worldgen.SingleThreadRandom;
import dev.kxnar.bta.worldgen.StoneLayers;
import java.util.Arrays;
import java.util.Random;

final class DiceTests {
    static void run() {
        var seeds = new Random(0x71ce);
        for (int i = 0; i < 200; i++) {
            long seed = i == 0 ? Long.MIN_VALUE : i == 1 ? -1 : seeds.nextLong();
            var stock = new Random(seed);
            var dice = new SingleThreadRandom(seed);
            for (int j = 0; j < 2000; j++) {
                int bound = seeds.nextInt(300) + 1, y = seeds.nextInt(12);
                switch (seeds.nextInt(8)) {
                    case 0 -> {
                        assert dice.nextInt(bound) == stock.nextInt(bound);
                    }
                    case 1 -> {
                        assert dice.nextFloat() == stock.nextFloat();
                    }
                    case 2 -> {
                        assert dice.nextDouble() == stock.nextDouble();
                    }
                    case 3 -> {
                        assert dice.nextLong() == stock.nextLong();
                    }
                    case 4 -> {
                        assert dice.nextGaussian() == stock.nextGaussian();
                    }
                    case 5 -> {
                        assert dice.reaches(y, 6) == (y >= 6 - stock.nextInt(3));
                    }
                    case 6 -> {
                        assert dice.within(y, 6) == (y <= 6 - stock.nextInt(3));
                    }
                    default -> {
                        dice.setSeed(bound);
                        stock.setSeed(bound);
                    }
                }
            }
        }
        // States from which the next draws are among the few that nextInt draws again.
        int again = 0;
        for (int bits = 0x7ffffffc; bits >= 0; bits++)
            for (int ahead = 1; ahead <= 9; ahead++)
                for (int low = 0; low < 50; low++) {
                    long state = ((long) bits << 17 | low * 2621L) & (1L << 48) - 1;
                    for (int k = 0; k < ahead; k++) state = back(state);
                    long seed = state ^ 0x5deece66dL;
                    var stock = new Random(seed);
                    var dice = new SingleThreadRandom(seed);
                    var floor = new BaseTerrain.FloorRandom(seed);
                    var slow = new BaseTerrain.FloorRandom(seed);
                    for (int k = 0; k < 12; k++) assert dice.reaches(5, 6) == (5 >= 6 - stock.nextInt(3));
                    assert dice.nextInt() == stock.nextInt();
                    for (int count : new int[] {0, 1, 4, 7, 8, 16}) {
                        var stepped = new Random(seed);
                        var skipped = new SingleThreadRandom(seed);
                        for (int k = 0; k < count; k++) stepped.nextInt(3);
                        skipped.skip(count);
                        assert skipped.nextInt() == stepped.nextInt();
                    }
                    floor.skip(16);
                    var serial = new Random(seed);
                    for (int k = 0; k < 16; k++) {
                        slow.next();
                        serial.nextInt(5);
                    }
                    for (int k = 0; k < 8; k++) {
                        int next = serial.nextInt(5);
                        assert floor.next() == next && slow.next() == next;
                    }
                    again++;
                }
        assert again == 4 * 9 * 50;
        stones();
        layers();
        noise();
        System.out.println("Unshared random numbers, skipped draws, whole cells and unread noise passed");
    }

    /** Predicted runs of stone, and stones picked one at a time, against the conditions as BTA has them. */
    private static void stones() {
        var random = new Random(77);
        var ids = new StoneLayers.Ids(1, 2, 3, 4);
        int predicted = 0, all = 0;
        for (int round = 0; round < 20000; round++) {
            boolean glacier = round % 5 == 0, tundra = round % 5 == 1;
            int minY = random.nextInt(3) * 16;
            var layers = new StoneLayers(
                    ids,
                    minY,
                    minY + (random.nextBoolean() ? 127 : 200),
                    random.nextBoolean(),
                    random.nextBoolean(),
                    random.nextBoolean(),
                    random.nextInt(25) - 12,
                    random.nextInt(25) - 12,
                    random.nextInt(25) - 12);
            long seed = random.nextLong();
            var original = new Random(seed);
            var fast = new SingleThreadRandom(seed);
            for (int y = layers.maxY(); y >= minY; ) {
                all++;
                long prediction = layers.predict(glacier, tundra, y);
                if (prediction == 0) {
                    assert originalStone(layers, glacier, tundra, y, original) == layers.pick(glacier, tundra, y, fast);
                    y--;
                    continue;
                }
                int lowest = Math.max(minY, StoneLayers.lowest(prediction)), stone = StoneLayers.stone(prediction);
                assert lowest <= y;
                fast.skip(StoneLayers.draws(prediction) * (y - lowest + 1));
                for (; y >= lowest; y--, predicted++)
                    assert originalStone(layers, glacier, tundra, y, original)
                            == (stone == 0 ? StoneLayers.KEEP : stone);
            }
            assert original.nextLong() == fast.nextLong();
        }
        assert predicted > all;
    }

    /** From SurfaceGeneratorOverworld.generateSurface. */
    private static int originalStone(StoneLayers l, boolean glacier, boolean tundra, int y, Random random) {
        int minY = l.minY(), granite = l.graniteShift(), limestone = l.limestoneShift();
        if (y >= minY + l.basaltShift() - random.nextInt(3)
                && y <= minY + 30 + l.basaltShift() - random.nextInt(3)
                && l.basalt()) return 1;
        if (glacier && y >= minY + 56 + granite / 4 - random.nextInt(3) && y <= l.maxY()) return 2;
        if (tundra
                && y >= minY + 56 + granite / 4 - random.nextInt(3)
                && y <= minY + 92 + granite / 8 - random.nextInt(3)) return 2;
        if (y >= minY + 64 + granite - random.nextInt(3)
                && y <= minY + 128 + granite - random.nextInt(3)
                && l.granite()) return 3;
        if (y >= minY + 64 + limestone - random.nextInt(3)
                && y <= minY + 128 + limestone - random.nextInt(3)
                && l.limestone()) return 4;
        return -1;
    }

    /** The state before this one. */
    private static long back(long state) {
        long mask = (1L << 48) - 1, inverse = 0xdfe05bcb1365L;
        assert (inverse * 0x5deece66dL & mask) == 1;
        return (state - 11) * inverse & mask;
    }

    /** BTA's interpolation, one block at a time. */
    private static void layers() {
        var random = new Random(5);
        for (int round = 0; round < 60; round++) {
            int height = round % 2 == 0 ? 128 : 256,
                    stride = height / 8 + 1,
                    cx = random.nextInt(4000) - 2000,
                    cz = random.nextInt(4000) - 2000;
            var layout = new BaseTerrain.Layout(null, cx, cz, 0, height, height / 2, 9, 1, 7);
            var density = new double[25 * stride];
            double wide = round % 3 == 0 ? 1e-7 : round % 3 == 1 ? 1 : 200;
            for (int x = 0; x < 5; x++)
                for (int z = 0; z < 5; z++)
                    for (int y = 0; y < stride; y++)
                        density[(x * 5 + z) * stride + y] = (height / 16.0 - y + random.nextGaussian() * 3)
                                * wide
                                * (random.nextInt(9) == 0 ? 0 : 1);
            var made = new BaseTerrain.Layers(layout, density);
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
                                    assert id == (section == null ? 0 : section[(y & 15) << 8 | z << 4 | x]);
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
            assert Arrays.equals(counts, made.counts);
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

    /** Noise of all three shapes, against BTA's steps written out for each sample. */
    private static void samples(Random random, int[] p) {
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
                        assert made[i++] == value * amplitude;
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
                        assert made[i] == value * amplitude;
                    }
                }
        }
    }

    private static void noise() {
        var random = new Random(9);
        int[] p = new int[512];
        for (int i = 0; i < 256; i++) p[i] = p[i + 256] = random.nextInt(256);
        samples(random, p);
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
                        assert Double.doubleToRawLongBits(some[i]) == Double.doubleToRawLongBits(all[i]);
                    else left++;
                }
                assert left > 100;
            }
        }
    }
}
