package dev.kxnar.bta;

import java.util.Arrays;
import java.util.concurrent.*;
import net.minecraft.core.world.noise.Noise3D;

/** One extra lane for two independent stock Perlin calls. No world, chunk, RNG or GL references. */
public final class NoisePair {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS,
            new SynchronousQueue<>(), job -> {
                Thread thread = new Thread(null, job, "BTA density", 0L, false);
                thread.setDaemon(true);
                return thread;
            });
    private static final ThreadLocal<double[]> NEXT = new ThreadLocal<>();
    private static final java.util.concurrent.atomic.AtomicBoolean REPORTED = new java.util.concurrent.atomic.AtomicBoolean();

    private NoisePair() {}

    public static NoiseWindow window() { return new NoiseWindow(WORKER); }

    public static double[] prepare(Noise3D low, Noise3D high, double x, double y, double z,
                                   int w, int h, int d, double sx, double sy, double sz) {
        if (NoiseWindow.ENABLED && Thread.currentThread() instanceof NoiseWindow.Demand demand) {
            var input = new NoiseWindow.Input(low, high, x, y, z, w, h, d, sx, sy, sz);
            var prepared = demand.btaopt$window().take(input);
            if (prepared != null) {
                if (AUDIT && !Arrays.equals(prepared[0], low.getRegion(null, x, y, z, w, h, d, sx, sy, sz)))
                    throw new AssertionError("prepared lower density drift");
                NEXT.set(prepared[1]);
                return prepared[0];
            }
        }
        // The pinned next instruction samples high with exactly the same dimensions and scales.
        // Only one caller can borrow the lane. A busy lane falls back without enqueueing.
        CompletableFuture<double[]> other;
        try {
            other = CompletableFuture.supplyAsync(
                    () -> high.getRegion(null, x, y, z, w, h, d, sx, sy, sz), WORKER);
        } catch (RejectedExecutionException busy) {
            return low.getRegion(null, x, y, z, w, h, d, sx, sy, sz);
        }
        double[] result;
        try {
            result = low.getRegion(null, x, y, z, w, h, d, sx, sy, sz);
        } finally {
            other.join();
        }
        NEXT.set(other.join());
        return result;
    }

    public static double[] consume(Noise3D high, double[] out, double x, double y, double z,
                                   int w, int h, int d, double sx, double sy, double sz) {
        double[] ready = NEXT.get();
        NEXT.remove();
        if (ready == null) return high.getRegion(out, x, y, z, w, h, d, sx, sy, sz);
        if (AUDIT) {
            if (!Arrays.equals(ready, high.getRegion(out, x, y, z, w, h, d, sx, sy, sz)))
                throw new AssertionError("density drift");
            if (REPORTED.compareAndSet(false, true)) System.out.println("AUDIT parallel density verified");
        }
        return ready;
    }
}
