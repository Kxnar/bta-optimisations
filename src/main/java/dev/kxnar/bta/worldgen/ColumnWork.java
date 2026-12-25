package dev.kxnar.bta.worldgen;

import static dev.kxnar.bta.worldgen.Column.DECORATED;
import static dev.kxnar.bta.worldgen.Column.LIT;
import static dev.kxnar.bta.worldgen.Column.LIVE;
import static dev.kxnar.bta.worldgen.Column.TERRAIN;

import dev.kxnar.bta.lighting.ColumnLightSolver;
import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.lighting.UnlitLava;
import dev.kxnar.bta.save.ChunkSaveBatch;
import dev.kxnar.bta.threads.Worker;
import dev.kxnar.bta.world.ChunkHooks;
import dev.kxnar.bta.world.ChunkMemoryPool;
import dev.kxnar.bta.world.ChunkMemoryPool.RetiredColumn;
import dev.kxnar.bta.world.RandomTickBands;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.chunk.ChunkSection;

/**
 * The jobs of the {@link ChunkPipeline}, see {@link ColumnJob}. Workers run them.
 *
 * Before a job starts the pipeline has reserved what it needs, so the slow part of each runs without
 * the lock. The job takes the lock at its end, to put the result into the graph.
 */
final class ColumnWork {
    private static final System.Logger LOG = System.getLogger("BTA Optimisations");
    /** {@link ColumnLightSolver} leaves out the sky if the world has a ceiling. */
    private static final int SECTIONS = 16;

    private static final int PAGE = 4096;

    private final ChunkPipeline pipeline;
    private final World world;
    private final ChunkLoader storage;
    private final byte[] sunlightPage;
    private final ReentrantLock lock;
    private final ColumnGraph graph;
    private final SaveBacklog saves;
    private final ColumnRecycler recycler;

    ColumnWork(
            ChunkPipeline pipeline,
            ChunkLoader storage,
            byte[] sunlightPage,
            ReentrantLock lock,
            ColumnGraph graph,
            SaveBacklog saves,
            ColumnRecycler recycler) {
        this.pipeline = pipeline;
        this.world = pipeline.world;
        this.storage = storage;
        this.sunlightPage = sunlightPage;
        this.lock = lock;
        this.graph = graph;
        this.saves = saves;
        this.recycler = recycler;
    }

    void run(ColumnJob job, Column column, Worker worker) {
        switch (job) {
            case MAKE_TERRAIN -> makeTerrain(worker, column);
            case DECORATE -> decorate(worker, column);
            case SOLVE_LIGHT -> solveLight(worker, column);
            case APPLY_DISTANT_WRITES -> applyDistantWrites(worker, column);
            case SAVE -> throw new IllegalArgumentException("Saving needs a chunk, not a column");
        }
    }

    // ---- Reading and writing the save.

    /** Writes the chunk with BTA's own code, in this thread. */
    void save(Chunk chunk) {
        try {
            storage.saveChunk(world, chunk);
        } catch (IOException e) {
            LOG.log(System.Logger.Level.ERROR, "Error saving chunk at " + chunk.pos.x + ", " + chunk.pos.z, e);
        }
        lock.lock();
        try {
            saves.written(chunk);
        } finally {
            lock.unlock();
        }
    }

    /** The column from the save, or null if it has never been saved. */
    Chunk load(int x, int z) {
        try {
            // An unloaded column may still be on its way to the region file.
            for (Chunk unsaved; (unsaved = claimUnsaved(x, z)) != null; ) save(unsaved);
            while (ChunkSaveBatch.pending(world, x, z)) LockSupport.parkNanos(200_000);
            Chunk chunk = storage.loadChunk(world, x, z);
            if (chunk == null) return null;
            ChunkMemoryPool.moveIntoPool(chunk);
            return chunk;
        } catch (IOException e) {
            LOG.log(System.Logger.Level.ERROR, "Error loading chunk at " + x + ", " + z, e);
            return null;
        }
    }

    private Chunk claimUnsaved(int x, int z) {
        lock.lock();
        try {
            return saves.claim(x, z);
        } finally {
            lock.unlock();
        }
    }

    // ---- Terrain.

    private void makeTerrain(Worker worker, Column column) {
        WorkerWorld workerWorld = worker.world(pipeline);
        recycleMemory();
        Chunk chunk = load(column.x, column.z);
        if (chunk == null) {
            chunk = workerWorld.generate(column.x, column.z);
            // Identical terrain can be generated again at any time.
            chunk.isModified = false;
        }
        UnlitLava.find(chunk, ColumnLightSolver.findLightSources(chunk));
        lock.lock();
        try {
            column.chunk = chunk;
            column.busy = false;
            graph.setStage(column, chunk.isTerrainPopulated ? DECORATED : TERRAIN);
        } finally {
            lock.unlock();
        }
    }

    /** Gives the memory of columns that have left to the pool, which this job is about to take from. */
    private void recycleMemory() {
        int most = ChunkMemoryPool.runningLow() ? 12 : 4;
        long oldestActivity = ChunkMemoryPool.oldestActivity();
        ChunkMemoryPool.recycleSome(oldestActivity);
        List<RetiredColumn> unused;
        lock.lock();
        try {
            unused = recycler.takeUnused(oldestActivity, most);
        } finally {
            lock.unlock();
        }
        for (var column : unused) column.recycle();
    }

    // ---- Decoration.

    private void decorate(Worker worker, Column column) {
        WorkerWorld workerWorld = worker.world(pipeline);
        var chunks = new Chunk[9];
        for (int i = 0; i < 9; i++) {
            chunks[i] = column.neighbours[i].chunk;
            setOwner(chunks[i], workerWorld, true);
        }
        List<DistantWrites> outside;
        int[] ticks;
        workerWorld.chunks.decorationBegins(column.x, column.z, chunks);
        try {
            workerWorld.decorate(column.chunk, chunks);
        } finally {
            outside = workerWorld.chunks.decorationEnds();
            ticks = workerWorld.drainTicks();
            for (Chunk chunk : chunks) chunk.isLoaded = false;
        }
        lock.lock();
        try {
            for (Column neighbour : column.neighbours) {
                neighbour.busy = false;
                neighbour.lightSources = null;
            }
            graph.setStage(column, DECORATED);
            if (ticks != null) keepScheduledTicks(ticks);
            for (DistantWrites writes : outside) pipeline.deliver(writes);
        } finally {
            lock.unlock();
        }
    }

    /** Leaves each block update with the column it is in. {@link Column#scheduledTicks} has the format. */
    private void keepScheduledTicks(int[] ticks) {
        for (int i = 0; i < ticks.length; i += 4) {
            Column column = graph.get(ticks[i] >> 4, ticks[i + 2] >> 4);
            if (column == null) continue;
            if (column.scheduledTicks == null) column.scheduledTicks = new IntArrayList(8);
            column.scheduledTicks.addElements(column.scheduledTicks.size(), ticks, i, 4);
        }
    }

    /** Tells the chunk, its block entities and, once it leaves the workers, its entities which world they are in. */
    static void setOwner(Chunk chunk, World world, boolean loaded) {
        ((ChunkHooks) (Object) chunk).btaopt$world(world);
        chunk.isLoaded = loaded;
        if (!chunk.tileEntityMap.isEmpty())
            for (TileEntity blockEntity : chunk.tileEntityMap.values()) blockEntity.worldObj = world;
        // Features may drop items. Those belong to the world their column ends up in.
        if (world instanceof WorkerWorld) return;
        for (int i = 0; i < SECTIONS; i++) {
            var entities = chunk.getSection(i).entities;
            if (!entities.isEmpty()) for (var entity : entities) entity.setWorld(world);
        }
    }

    private void applyDistantWrites(Worker worker, Column column) {
        List<DistantWrites> writes;
        lock.lock();
        try {
            writes = column.distantWrites;
            column.distantWrites = null;
        } finally {
            lock.unlock();
        }
        if (writes != null) {
            setOwner(column.chunk, worker.world(pipeline), false);
            for (DistantWrites some : writes) some.applyTo(column.chunk);
        }
        lock.lock();
        try {
            column.busy = false;
            column.lightSources = null;
            // A light pass may have finished while the write was pending.
            graph.undoLightAround(column);
        } finally {
            lock.unlock();
        }
    }

    // ---- Light.

    private void solveLight(Worker worker, Column column) {
        var chunks = new Chunk[9];
        var lightSources = new int[9][];
        for (int i = 0; i < 9; i++) {
            Column neighbour = column.neighbours[i];
            chunks[i] = neighbour.chunk;
            int edits = ((ChunkHooks) (Object) chunks[i]).btaopt$edits();
            column.editCountsWhenLit[i] = edits;
            int[] sources = neighbour.lightSources;
            if (sources == null || neighbour.lightSourcesEditCount != edits) {
                sources = ColumnLightSolver.findLightSources(chunks[i]);
                neighbour.lightSourcesEditCount = edits;
                neighbour.lightSources = sources;
            }
            lightSources[i] = sources;
        }
        byte[][] pages = worker.lightSolver.solve(chunks, lightSources, hasSky(), sunlightPage);
        column.unlitLavaHeight = worker.lightSolver.unlitLavaHeight();

        Chunk chunk = column.chunk;
        byte[][] oldPages = replaceLight(chunk, pages);
        noteBlockTraits(chunk);
        if (UnlitLava.of(chunk) != null) UnlitLava.find(chunk, lightSources[4]);
        setOwner(chunk, world, false);
        for (TileEntity blockEntity : chunk.tileEntityMap.values()) blockEntity.validate();

        lock.lock();
        try {
            column.busy = false;
            recycler.add(new RetiredColumn(column.x, column.z, null, oldPages));
            boolean stillValid = true;
            for (Column neighbour : column.neighbours) {
                neighbour.readers--;
                if (neighbour.distantWrites != null && neighbour.stage != LIVE) stillValid = false;
            }
            if (stillValid) graph.setStage(column, LIT);
        } finally {
            lock.unlock();
        }
    }

    private boolean hasSky() {
        return !world.getWorldType().hasCeiling();
    }

    /** Puts the light into the chunk and returns the arrays that were there and that nobody shares. */
    private static byte[][] replaceLight(Chunk chunk, byte[][] pages) {
        var oldPages = new byte[SECTIONS][];
        boolean differs = false;
        for (int i = 0; i < SECTIONS; i++) {
            var section = chunk.getSection(i);
            byte[] page = pages[i], old = section.lightData;
            if (!differs) differs = page == null ? old != null && !isAllDark(old) : !Arrays.equals(page, old);
            if (old != null && old.length == PAGE && !SharedLightPages.isShared(old)) oldPages[i] = old;
            section.lightData = page;
        }
        if (differs) chunk.isModified = true;
        return oldPages;
    }

    private static boolean isAllDark(byte[] page) {
        for (byte light : page) if (light != 0) return false;
        return true;
    }

    /**
     * Notes what the game thread would otherwise have to look for block by block: whether any block reacts
     * when its column loads, and which quarters of each section have blocks with random ticks.
     */
    private static void noteBlockTraits(Chunk chunk) {
        boolean quiet = true;
        // BTA skips air. If another mod gives it ticks, the shortcut would be wrong.
        boolean bandsKnown = chunk.getClass() == Chunk.class && !Blocks.shouldTick[0];
        long bands = 0;
        for (int i = 0; i < SECTIONS; i++) {
            var section = chunk.getSection(i);
            if (quiet && section.blocks != null) quiet = !BlockTraits.anyReacts(section.blocks);
            if (section.getClass() != ChunkSection.class || section.yPosition != i || section.chunk != chunk)
                bandsKnown = false;
            if (bandsKnown) bands |= (long) RandomTickBands.flags(section.blocks, Blocks.shouldTick) << (i << 2);
        }
        ((ChunkHooks) (Object) chunk).btaopt$quiet(quiet);
        if (bandsKnown) ((RandomTickBands) (Object) chunk).btaopt$seed(bands);
    }

    /**
     * Light for columns that are saved before their surroundings are finished. This mod solves them again
     * when they load. Without it BTA uses what is stored. Lock held, and no job is running.
     */
    void solveTemporaryLight(List<Column> columns) {
        var solvers = ThreadLocal.withInitial(ColumnLightSolver::new);
        columns.parallelStream().forEach(column -> {
            var chunks = new Chunk[9];
            var lightSources = new int[9][];
            for (int i = 0; i < 9; i++) {
                Column neighbour = column.neighbours[i];
                // A column that does not exist yet most likely resembles this one.
                boolean exists = neighbour != null && neighbour.hasTerrain();
                chunks[i] = exists ? neighbour.chunk : column.chunk;
                // Its light would wake lava that is dark in the original.
                lightSources[i] = exists ? ColumnLightSolver.findLightSources(chunks[i]) : new int[0];
            }
            byte[][] pages = solvers.get().solve(chunks, lightSources, hasSky(), sunlightPage);
            for (int i = 0; i < SECTIONS; i++) column.chunk.getSection(i).lightData = pages[i];
        });
    }
}
