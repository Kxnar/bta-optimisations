package dev.kxnar.bta.threads;

import dev.kxnar.bta.lighting.ColumnLightSolver;
import dev.kxnar.bta.worldgen.ChunkPipeline;
import dev.kxnar.bta.worldgen.WorkerWorld;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * A background thread that may run world generation, lighting and meshing.
 * It owns every piece of scratch that BTA keeps in static fields, so any number
 * of workers can run BTA's own block and feature code next to the game thread.
 */
public final class Worker extends Thread {
    final int index;
    WorkerWorld site;
    /** When its current job began, or 0. */
    volatile long since;

    public final ColumnLightSolver flood = new ColumnLightSolver();
    /** Scratch owned by the mesher. */
    public Object mesher;

    // Replacements for BTA's static decoration state. See Statics.
    public boolean fall, decay = true;
    public int fluidX, fluidZ, fluidCount;
    public long tick;
    public final int[] fluidMap = new int[256];
    public final IntArrayList holes = new IntArrayList(), walls = new IntArrayList();
    public final Long2IntOpenHashMap vents = new Long2IntOpenHashMap();

    Worker(int index) {
        super(null, null, "BTA worker " + index, 0, false);
        this.index = index;
        setDaemon(true);
        setPriority(Math.max(MIN_PRIORITY, NORM_PRIORITY - 2));
    }

    public static Worker current() {
        return Thread.currentThread() instanceof Worker w ? w : null;
    }

    public WorkerWorld site(ChunkPipeline owner) {
        if (site == null || site.pipeline != owner) site = WorkerWorld.open(owner);
        return site;
    }

    @Override
    public void run() {
        ThreadPriority.background();
        WorkerPool.work(this);
    }
}
