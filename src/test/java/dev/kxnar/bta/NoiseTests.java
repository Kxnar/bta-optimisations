package dev.kxnar.bta;

import java.util.Random;
import java.util.concurrent.*;
import net.minecraft.core.world.noise.*;

/** Force contention, then run overlapping callers at different origins and seeds. */
final class NoiseTests {
    private static void check(double[] computed, double[] serial) {
        assert computed.length == serial.length;
        for (int i = 0; i < serial.length; i++)
            assert Double.doubleToRawLongBits(computed[i]) == Double.doubleToRawLongBits(serial[i]);
    }

    private static void pair(Noise3D low, Noise3D high, int x, int z) {
        double s = 684.412;
        double[] a = NoisePair.prepare(low, high, x, 0, z, 5, 17, 5, s, s, s);
        double[] b = NoisePair.consume(high, null, x, 0, z, 5, 17, 5, s, s, s);
        check(a, low.getRegion(null, x, 0, z, 5, 17, 5, s, s, s));
        check(b, high.getRegion(null, x, 0, z, 5, 17, 5, s, s, s));
    }

    static void run() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var gated = new ImprovedPerlinNoise(new Random(927)) {
            @Override public double[] getRegion(double[] out, double x, double y, double z,
                    int w, int h, int d, double sx, double sy, double sz) {
                started.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("worker not released");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return super.getRegion(out, x, y, z, w, h, d, sx, sy, sz);
            }
        };
        var callers = Executors.newFixedThreadPool(4);
        try {
            var low = new ImprovedPerlinNoise(new Random(822));
            var high = new ImprovedPerlinNoise(new Random(128));
            var first = callers.submit(() -> pair(low, gated, -7, 15));
            try {
                if (!started.await(10, TimeUnit.SECONDS)) throw new AssertionError("no density worker");
                // This must finish on the caller while the worker is still occupied.
                callers.submit(() -> pair(low, high, 10, -31)).get(5, TimeUnit.SECONDS);
                assert !first.isDone();
            } finally {
                release.countDown();
            }
            first.get(10, TimeUnit.SECONDS);
            var results = new Future<?>[4];
            for (int j = 0; j < results.length; ++j) {
                long seed = new long[]{0, 1, Long.MIN_VALUE, Long.MAX_VALUE}[j];
                results[j] = callers.submit(() -> {
                    var a = new FractalNoise3D<>(ImprovedPerlinNoise.genOctaves(seed, 16, 0));
                    var b = new FractalNoise3D<>(ImprovedPerlinNoise.genOctaves(seed, 16, 16));
                    var rng = new Random(seed);
                    for (int i = 0; i < 64; i++) pair(a, b, rng.nextInt(), rng.nextInt());
                });
            }
            for (var result : results) result.get(30, TimeUnit.SECONDS);
        } finally {
            callers.shutdownNow();
        }
        System.out.println("Concurrent density arrays and busy-worker serial fallback passed");
    }
}
