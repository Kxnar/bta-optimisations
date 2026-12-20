package dev.kxnar.bta;

import java.util.concurrent.*;
import net.minecraft.core.world.noise.Noise3D;

/**
 * A single speculative result per chunk thread. The worker receives a pair of pure
 * octave banks and scalar coordinates. It cannot publish, decorate or query a world.
 */
public final class NoiseWindow {
    public interface Demand {
        NoiseWindow btaopt$window();
        boolean btaopt$parked();
        RegionReadAhead btaopt$reads();
        net.minecraft.core.world.pos.ChunkPos btaopt$next();
        void btaopt$forecast();
    }

    public record Input(Noise3D low, Noise3D high, double x, double y, double z,
                        int w, int h, int d, double sx, double sy, double sz) {
        private double[][] compute() {
            return new double[][]{
                low.getRegion(null, x, y, z, w, h, d, sx, sy, sz),
                high.getRegion(null, x, y, z, w, h, d, sx, sy, sz)
            };
        }
    }

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    public static final boolean ENABLED = AUDIT || Boolean.getBoolean("btaopt.lookahead");
    private final Executor executor;
    private Input previous, expected;
    private CompletableFuture<double[][]> result;
    private volatile boolean closed;
    private int hits, discarded;

    public NoiseWindow(Executor executor) { this.executor = executor; }

    public synchronized double[][] take(Input current) {
        if (closed) return null;
        previous = current;
        if (result == null) return null;
        boolean same = expected.low == current.low && expected.high == current.high
                && expected.equals(current);
        var output = drain(same);
        if (output != null && AUDIT && ++hits % 8 == 1)
            System.out.println("AUDIT prepared density hits=" + hits + " discarded=" + discarded);
        return output;
    }

    public synchronized void prime(int chunkX, int chunkZ) {
        if (closed || previous == null || result != null) return;
        Input p = previous;
        Input request = new Input(p.low, p.high, chunkX*4, p.y, chunkZ*4,
                p.w, p.h, p.d, p.sx, p.sy, p.sz);
        previous = null;
        try {
            result = CompletableFuture.supplyAsync(request::compute, executor);
            expected = request;
        } catch (RejectedExecutionException busy) {
            // Never compete with a pending synchronous generation request.
        }
    }

    private double[][] drain(boolean use) {
        if (result == null) return null;
        try {
            double[][] fields = result.join();
            if (!use) discarded++;
            return use ? fields : null;
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof Error error) throw error;
            if (AUDIT) throw failure;
            return null; // An actual request always gets the original synchronous fallback.
        } finally {
            result = null;
            expected = null;
        }
    }

    public synchronized void idle() {
        previous = null;
        drain(false);
    }

    public boolean closed() { return closed; }

    public synchronized void close() {
        closed = true;
        idle();
    }
}
