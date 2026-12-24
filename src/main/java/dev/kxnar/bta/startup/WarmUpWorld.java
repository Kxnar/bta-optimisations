package dev.kxnar.bta.startup;

import dev.kxnar.bta.mesh.MeshScratch;
import dev.kxnar.bta.threads.Worker;
import dev.kxnar.bta.threads.WorkerPool;
import dev.kxnar.bta.world.ChunkMemoryPool;
import dev.kxnar.bta.worldgen.ChunkPipeline;
import dev.kxnar.bta.worldgen.Column;
import dev.kxnar.bta.worldgen.WorkerWorld;
import dev.kxnar.bta.worldgen.WorkerWorldHooks;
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
 * Generates, lights and meshes a few columns of a world that exists only in
 * memory while the title screen is up. Java runs new code in an interpreter
 * first and compiles it once it has been used a lot, which made the first
 * seconds of the first world the slowest. Nothing is saved or shown, and the
 * whole thing stops as soon as a real world opens.
 */
public final class WarmUpWorld implements WorkerPool.Source {
    private static final int REACH = Integer.getInteger("btaopt.rehearsal", 8);
    private static final int CROWD = Math.max(1, WorkerPool.SIZE / 2);
    private static WarmUpWorld running;

    private final Map<Long, Chunk> columns = new HashMap<>();
    private final ArrayDeque<Chunk[]> ready = new ArrayDeque<>();
    private ChunkPipeline pipeline;
    private World world;
    private int busy, left = (2 * REACH - 1) * (2 * REACH - 1);
    private volatile boolean over;
    private boolean started;

    /** Called when the game has finished starting. */
    public static void begin() {
        // Links a hundred lambdas, otherwise in the tick that has the first particle.
        ParticleDispatcher.getInstance();
        // Without our chunk pipeline there is nothing to rehearse.
        if (REACH < 2 || running != null || !WorkerWorldHooks.class.isAssignableFrom(World.class)) return;
        running = new WarmUpWorld();
        ChunkMemoryPool.startFilling();
        WorkerPool.join(running);
    }

    /** A real world is about to be made. */
    public static void end() {
        var r = running;
        if (r != null && !r.over) r.finish();
    }

    private void finish() {
        over = true;
        WorkerPool.leave(this);
        // World construction is not safe on two threads, so wait for that part.
        synchronized (WorkerWorld.class) {
        }
        ChunkPipeline p;
        synchronized (this) {
            p = pipeline;
            columns.clear();
            ready.clear();
        }
        if (p != null) p.abandon();
    }

    @Override
    public boolean work(Worker worker, int kind) {
        // Behind everything that a real world asks for.
        if (kind != WorkerPool.IDLE || over) return false;
        Chunk[] near;
        synchronized (this) {
            if (busy >= (started ? CROWD : 1)) return false;
            busy++;
            near = ready.poll();
        }
        try {
            if (!started) open();
            else if (near != null) mesh(worker, near);
            else if (!pipeline.work(worker, WorkerPool.NORMAL)) return false;
            else collect();
            return true;
        } catch (Throwable failure) {
            // It only exists to save time. The real world reports real problems.
            System.getLogger("BTA Optimisations").log(System.Logger.Level.DEBUG, "Rehearsal stopped", failure);
            finish();
            return true;
        } finally {
            boolean done;
            synchronized (this) {
                busy--;
                done = left <= 0 && ready.isEmpty();
            }
            if (done && !over) finish();
            else WorkerPool.wake();
        }
    }

    private void open() {
        synchronized (WorkerWorld.class) {
            if (over) return;
            var config = new WorldConfiguration();
            config.setWorldName("Rehearsal");
            config.setNumericSeed(1);
            world = new Stage(config);
            pipeline = ChunkPipeline.offstage(world, REACH);
            started = true;
        }
    }

    private synchronized void collect() {
        for (Column column; (column = pipeline.takeFinished()) != null; ) {
            Chunk chunk = column.chunk();
            columns.put(key(chunk.pos.x, chunk.pos.z), chunk);
            for (int dz = -1; dz <= 1; dz++)
                for (int dx = -1; dx <= 1; dx++) {
                    var near = new Chunk[9];
                    int found = 0;
                    for (int i = 0; i < 9; i++) {
                        near[i] = columns.get(key(chunk.pos.x + dx + i % 3 - 1, chunk.pos.z + dz + i / 3 - 1));
                        if (near[i] != null) found++;
                    }
                    if (found == 9) ready.add(near);
                }
        }
    }

    private void mesh(Worker worker, Chunk[] near) {
        var scratch = MeshScratch.of(worker);
        for (int y = 0; y < 16 && !over; y++)
            scratch.mesher.build(scratch, world, near, near[4].pos.x << 4, y << 4, near[4].pos.z << 4, true);
        synchronized (this) {
            left--;
        }
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    /** Has the default settings, no storage and no resident columns. */
    private static final class Stage extends World {
        Stage(WorldConfiguration config) {
            super(
                    Dimension.OVERWORLD,
                    new LevelStorageDummy(),
                    config,
                    new LevelData(config),
                    new DimensionData(Dimension.OVERWORLD, config));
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
