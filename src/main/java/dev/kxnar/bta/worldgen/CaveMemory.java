package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.world.ChunkMemoryPool;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Keeps the steps of all tunnels of a world in a few large arrays from the {@link ChunkMemoryPool}. There are thousands of
 * tunnels, and an array for each would give the garbage collector a lot to copy.
 */
final class CaveMemory {
    private static final int LEFT_SLAB_LENGTH = ChunkMemoryPool.CAVE_SLAB_LENGTH / CaveTunnel.NUMBERS_PER_STEP;

    /** The arrays that a thread is filling at the moment. */
    private static final class Filling {
        CaveMemory owner;
        double[] slab;
        byte[] leftSlab;
        int used;
    }

    private static final ThreadLocal<Filling> FILLING = ThreadLocal.withInitial(Filling::new);

    // Hold the lock of slabs to use either.
    private final ArrayList<double[]> slabs = new ArrayList<>();
    private final ArrayList<Filling> threads = new ArrayList<>();

    /** Copies the first {@code stepCount} steps and their remaining-step counts into shared slabs. */
    void keep(CaveTunnel tunnel, double[] steps, byte[] stepsLeft, int stepCount) {
        int length = stepCount * CaveTunnel.NUMBERS_PER_STEP;
        if (length > ChunkMemoryPool.CAVE_SLAB_LENGTH) {
            tunnel.steps = Arrays.copyOf(steps, length);
            tunnel.stepsLeft = Arrays.copyOf(stepsLeft, stepCount);
            tunnel.base = 0;
            tunnel.leftBase = 0;
            return;
        }
        var filling = FILLING.get();
        if (filling.owner != this || filling.used + length > filling.slab.length) beginSlab(filling);
        int base = filling.used;
        int leftBase = base >>> 2;
        System.arraycopy(steps, 0, filling.slab, base, length);
        System.arraycopy(stepsLeft, 0, filling.leftSlab, leftBase, stepCount);
        tunnel.steps = filling.slab;
        tunnel.base = base;
        tunnel.stepsLeft = filling.leftSlab;
        tunnel.leftBase = leftBase;
        filling.used = base + length;
    }

    private void beginSlab(Filling filling) {
        double[] slab = ChunkMemoryPool.takeCaveSlab();
        byte[] leftSlab = new byte[LEFT_SLAB_LENGTH];
        synchronized (slabs) {
            slabs.add(slab);
            if (filling.owner != this) {
                filling.owner = this;
                threads.add(filling);
            }
        }
        filling.slab = slab;
        filling.leftSlab = leftSlab;
        filling.used = 0;
    }

    /** Gives all arrays back. No worker may be using this any more. */
    void release() {
        synchronized (slabs) {
            for (var filling : threads)
                if (filling.owner == this) {
                    filling.owner = null;
                    filling.slab = null;
                    filling.leftSlab = null;
                    filling.used = 0;
                }
            threads.clear();
            ChunkMemoryPool.retireCaveSlabs(slabs);
            slabs.clear();
        }
    }
}
