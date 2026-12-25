package btaoptimisations.worldgen;

import btaoptimisations.world.ChunkMemoryPool;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Keeps the steps of all tunnels of a world in a few large arrays from the {@link ChunkMemoryPool}. There are thousands of
 * tunnels, and an array for each would give the garbage collector a lot to copy.
 */
final class CaveMemory {
    /** The array that a thread is filling at the moment. */
    private static final class Filling {
        CaveMemory owner;
        double[] slab;
        int used;
    }

    private static final ThreadLocal<Filling> FILLING = ThreadLocal.withInitial(Filling::new);

    // Hold the lock of slabs to use either.
    private final ArrayList<double[]> slabs = new ArrayList<>();
    private final ArrayList<Filling> threads = new ArrayList<>();

    /** Copies the first {@code length} numbers of {@code steps} and tells the tunnel where they are. */
    void keep(CaveTunnel tunnel, double[] steps, int length) {
        if (length > ChunkMemoryPool.CAVE_SLAB_LENGTH) {
            tunnel.steps = Arrays.copyOf(steps, length);
            return;
        }
        var filling = FILLING.get();
        if (filling.owner != this || filling.used + length > filling.slab.length) beginSlab(filling);
        System.arraycopy(steps, 0, filling.slab, filling.used, length);
        tunnel.steps = filling.slab;
        tunnel.base = filling.used;
        filling.used += length;
    }

    private void beginSlab(Filling filling) {
        double[] slab = ChunkMemoryPool.takeCaveSlab();
        synchronized (slabs) {
            slabs.add(slab);
            if (filling.owner != this) {
                filling.owner = this;
                threads.add(filling);
            }
        }
        filling.slab = slab;
        filling.used = 0;
    }

    /** Gives all arrays back. No worker may be using this any more. */
    void release() {
        synchronized (slabs) {
            for (var filling : threads)
                if (filling.owner == this) {
                    filling.owner = null;
                    filling.slab = null;
                    filling.used = 0;
                }
            threads.clear();
            ChunkMemoryPool.retireCaveSlabs(slabs);
            slabs.clear();
        }
    }
}
