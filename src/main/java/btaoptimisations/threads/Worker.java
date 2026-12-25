package btaoptimisations.threads;

import btaoptimisations.lighting.ColumnLightSolver;
import btaoptimisations.worldgen.ChunkPipeline;
import btaoptimisations.worldgen.WorkerWorld;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * A background thread for world generation, lighting, meshes and saves.
 *
 * <p>BTA keeps scratch values of its block and feature code in static fields. Every worker has its own copies, so many
 * of them can run that code at the same time. See {@link PerThreadState}.
 */
public final class Worker extends Thread {
    final int index;
    private WorkerWorld world;
    /** When its current job began, or 0 between jobs. */
    volatile long jobStart;

    public final ColumnLightSolver lightSolver = new ColumnLightSolver();
    /** The {@link btaoptimisations.mesh.MeshScratch} of this thread, made when it builds its first mesh. */
    public Object meshScratch;

    boolean fallInstantly, enableDecay = true;
    long tickCounter;
    int fluidX, fluidZ, fluidMaxCount;
    final int[] fluidDistances = new int[256];
    final IntArrayList fluidQueue1 = new IntArrayList(), fluidQueue2 = new IntArrayList();
    final Long2IntOpenHashMap ventOwners = new Long2IntOpenHashMap();

    Worker(int index) {
        super(null, null, "BTA worker " + index, 0, false);
        this.index = index;
        setDaemon(true);
        setPriority(Math.max(MIN_PRIORITY, NORM_PRIORITY - 2));
    }

    /** The worker that calls this, or null on any other thread. */
    public static Worker current() {
        return Thread.currentThread() instanceof Worker worker ? worker : null;
    }

    /** What this worker sees as the world while it works for this pipeline. */
    public WorkerWorld world(ChunkPipeline owner) {
        if (world == null || world.pipeline != owner) world = WorkerWorld.open(owner);
        return world;
    }

    @Override
    public void run() {
        ThreadPriority.background();
        WorkerPool.run(this);
    }
}
