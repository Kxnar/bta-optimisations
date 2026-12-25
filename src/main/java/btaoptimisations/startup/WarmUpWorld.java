package btaoptimisations.startup;

import btaoptimisations.mesh.MeshScratch;
import btaoptimisations.threads.Worker;
import btaoptimisations.threads.WorkerPool;
import btaoptimisations.world.ChunkMemoryPool;
import btaoptimisations.world.WorldHooks;
import btaoptimisations.worldgen.ChunkPipeline;
import btaoptimisations.worldgen.Column;
import btaoptimisations.worldgen.WorkerWorld;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.render.particle.ParticleDispatcher;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.save.DimensionData;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.LevelStorage;
import net.minecraft.core.world.save.LevelStorageDummy;
import net.minecraft.core.world.settings.WorldConfiguration;

/**
 * Generates, lights and meshes some columns of a world that exists only in memory, while the title screen is up. Java
 * runs new code slowly at first and compiles it once it has been used a lot, so without this the first seconds in the
 * first world are the slowest. Nothing is saved or shown, and it ends as soon as a real world opens.
 */
public final class WarmUpWorld implements WorkerPool.Source {
    /** Render distance of this world. Less than 2 turns it off. */
    private static final int RADIUS = Integer.getInteger("btaopt.rehearsal", 8);

    private static final int MAX_WORKERS = Math.max(1, WorkerPool.SIZE / 2);
    private static final int SECTIONS = 16;

    /** That of this run of the game, or null if there has been none. */
    private static WarmUpWorld instance;

    private World world;
    private ChunkPipeline pipeline;
    private boolean isOpen;
    private volatile boolean isOver;

    // The rest is guarded by this object.
    private int workersBusy;
    /** Columns that are finished except for their meshes. */
    private final Map<Long, Chunk> columns = new HashMap<>();
    /** Columns to mesh, each with the ones around it, by z and then x. */
    private final ArrayDeque<Chunk[]> toMesh = new ArrayDeque<>();
    /** The outermost columns have too few neighbours for a mesh. */
    private int columnsUnmeshed = (2 * RADIUS - 1) * (2 * RADIUS - 1);

    /** To be called when the game has finished starting. */
    public static void begin() {
        // Loading this class takes long enough to see when the first particle does it.
        ParticleDispatcher.getInstance();
        boolean isOurWorldCodeOn = WorldHooks.class.isAssignableFrom(World.class);
        if (RADIUS < 2 || instance != null || !isOurWorldCodeOn) return;
        instance = new WarmUpWorld();
        ChunkMemoryPool.startFilling();
        WorkerPool.join(instance);
    }

    /** To be called before a real world is made. */
    public static void end() {
        if (instance != null && !instance.isOver) instance.finish();
    }

    private void finish() {
        isOver = true;
        WorkerPool.leave(this);
        // If a worker is still opening this world, wait for it: making two worlds at once is not safe.
        synchronized (WorkerWorld.class) {
        }
        synchronized (this) {
            columns.clear();
            toMesh.clear();
        }
        if (pipeline != null) pipeline.abandon();
    }

    @Override
    public boolean work(Worker worker, int priority) {
        if (priority != WorkerPool.IDLE || isOver) return false;
        Chunk[] nextToMesh;
        synchronized (this) {
            if (workersBusy >= (isOpen ? MAX_WORKERS : 1)) return false;
            workersBusy++;
            nextToMesh = toMesh.poll();
        }
        try {
            if (!isOpen) open();
            else if (nextToMesh != null) mesh(worker, nextToMesh);
            else if (!pipeline.work(worker, WorkerPool.NORMAL)) return false;
            else collectColumns();
            return true;
        } catch (Throwable failure) {
            // This only exists to save time. If there is a real problem, the real world will report it.
            System.getLogger("BTA Optimisations").log(System.Logger.Level.DEBUG, "The warm-up stopped", failure);
            finish();
            return true;
        } finally {
            boolean isDone;
            synchronized (this) {
                workersBusy--;
                isDone = columnsUnmeshed <= 0 && toMesh.isEmpty();
            }
            if (!isDone) WorkerPool.wake();
            else if (!isOver) finish();
        }
    }

    private void open() {
        synchronized (WorkerWorld.class) {
            if (isOver) return;
            var settings = new WorldConfiguration();
            settings.setWorldName("Warm-up");
            settings.setNumericSeed(1);
            world = new WorldInMemory(settings);
            pipeline = ChunkPipeline.forWarmUp(world, RADIUS);
            isOpen = true;
        }
    }

    /** Takes over the columns that are finished, and finds out which can be meshed now. */
    private synchronized void collectColumns() {
        for (Column column; (column = pipeline.takeFinished()) != null; ) {
            var chunk = column.chunk();
            columns.put(key(chunk.pos.x, chunk.pos.z), chunk);
            for (int z = chunk.pos.z - 1; z <= chunk.pos.z + 1; z++) {
                for (int x = chunk.pos.x - 1; x <= chunk.pos.x + 1; x++) {
                    var around = columnsAround(x, z);
                    if (around != null) toMesh.add(around);
                }
            }
        }
    }

    /** Nine columns, or null if one of them is missing. */
    private Chunk[] columnsAround(int x, int z) {
        var around = new Chunk[9];
        for (int i = 0; i < 9; i++) {
            around[i] = columns.get(key(x + i % 3 - 1, z + i / 3 - 1));
            if (around[i] == null) return null;
        }
        return around;
    }

    private void mesh(Worker worker, Chunk[] columnsAround) {
        var scratch = MeshScratch.of(worker);
        var position = columnsAround[4].pos;
        for (int y = 0; y < SECTIONS && !isOver; y++) {
            scratch.mesher.build(scratch, world, columnsAround, position.x << 4, y << 4, position.z << 4, true);
        }
        synchronized (this) {
            columnsUnmeshed--;
        }
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    /** An overworld with the default settings and no save folder. */
    private static final class WorldInMemory extends World {
        WorldInMemory(WorldConfiguration settings) {
            super(
                    Dimension.OVERWORLD,
                    new LevelStorageDummy(),
                    settings,
                    new LevelData(settings),
                    new DimensionData(Dimension.OVERWORLD, settings));
        }

        @Override
        public void setLightningFlicker(int value) {
            lightningFlicker = value;
        }

        @Override
        protected ChunkProvider createChunkProvider(LevelStorage storage) {
            return ChunkPipeline.emptyProvider();
        }
    }
}
