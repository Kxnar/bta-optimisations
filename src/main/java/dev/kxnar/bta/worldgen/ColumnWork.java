package dev.kxnar.bta.worldgen;

import static dev.kxnar.bta.worldgen.Column.DECORATED;
import static dev.kxnar.bta.worldgen.Column.LIT;
import static dev.kxnar.bta.worldgen.Column.LIVE;
import static dev.kxnar.bta.worldgen.Column.TERRAIN;

import dev.kxnar.bta.lighting.ColumnLightSolver;
import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.lighting.UnlitLava;
import dev.kxnar.bta.save.SaveThread;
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
 * What workers do in each {@link ColumnJob}.
 *
 * <p>The {@link ChunkPipeline} has reserved the columns before a job starts, so its slow part runs without the lock. Only at
 * its end does the job take the lock, to release the columns and put the result into the {@link ColumnGraph}.
 */
final class ColumnWork {
    private static final System.Logger LOG = System.getLogger("BTA Optimisations");
    private static final int SECTIONS = 16;
    /** Bytes of light in a section. */
    private static final int PAGE_LENGTH = 4096;
    /** Columns to give back to the pool with each new one. More while the pool is running low. */
    private static final int RECYCLED_PER_JOB = 4, RECYCLED_PER_JOB_WHEN_LOW = 12;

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

    /** Saves the chunk with BTA's code on this thread. */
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
            // It may have been unloaded only just now, and not be in the save yet.
            for (Chunk unsaved; (unsaved = claimUnsaved(x, z)) != null; ) save(unsaved);
            while (SaveThread.hasToWrite(world, x, z)) LockSupport.parkNanos(200_000);
            Chunk chunk = storage.loadChunk(world, x, z);
            if (chunk == null) return null;
            ChunkMemoryPool.moveIntoPool(chunk);
            return chunk;
        } catch (IOException e) {
            LOG.log(System.Logger.Level.ERROR, "Error loading chunk at " + x + ", " + z, e);
            return null;
        }
    }

    /** Takes a version of this column that is not saved yet, or returns null. */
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
            // Nobody has to save it, because it can be generated again.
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

    /** Gives memory of unloaded columns to the pool, because this job is about to take some. */
    private void recycleMemory() {
        int most = ChunkMemoryPool.runningLow() ? RECYCLED_PER_JOB_WHEN_LOW : RECYCLED_PER_JOB;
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
            ticks = workerWorld.takeTicks();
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

    /** Gives each tick to the column that it is in. See {@link Column#scheduledTicks} for the format. */
    private void keepScheduledTicks(int[] ticks) {
        for (int i = 0; i < ticks.length; i += 4) {
            Column column = graph.get(ticks[i] >> 4, ticks[i + 2] >> 4);
            if (column == null) continue;
            if (column.scheduledTicks == null) column.scheduledTicks = new IntArrayList(8);
            column.scheduledTicks.addElements(column.scheduledTicks.size(), ticks, i, 4);
        }
    }

    /** Tells the chunk and everything in it which world they are in. */
    static void setOwner(Chunk chunk, World world, boolean loaded) {
        ChunkHooks.of(chunk).btaopt$setWorld(world);
        chunk.isLoaded = loaded;
        if (!chunk.tileEntityMap.isEmpty())
            for (TileEntity blockEntity : chunk.tileEntityMap.values()) blockEntity.worldObj = world;
        // Entities must never see the world of a worker. The decorator can leave some, such as dropped items.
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
            int edits = ChunkHooks.of(chunks[i]).btaopt$edits();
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

    /** Puts the light into the chunk. Returns the old arrays, with null for those that other chunks also use. */
    private static byte[][] replaceLight(Chunk chunk, byte[][] pages) {
        var oldPages = new byte[SECTIONS][];
        boolean differs = false;
        for (int i = 0; i < SECTIONS; i++) {
            var section = chunk.getSection(i);
            byte[] page = pages[i], old = section.lightData;
            if (!differs) differs = page == null ? old != null && !isAllDark(old) : !Arrays.equals(page, old);
            if (old != null && old.length == PAGE_LENGTH && !SharedLightPages.isShared(old)) oldPages[i] = old;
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
     * Finds out whether any block reacts when its column loads, and where the blocks with random ticks are. The game thread
     * would otherwise have to look at every block for that.
     */
    private static void noteBlockTraits(Chunk chunk) {
        boolean ignoresLoading = true;
        // RandomTickBands never looks for air, so it would be wrong if another mod gives random ticks to air.
        boolean areBandsKnown = chunk.getClass() == Chunk.class && !Blocks.shouldTick[0];
        long bands = 0;
        for (int i = 0; i < SECTIONS; i++) {
            var section = chunk.getSection(i);
            if (ignoresLoading && section.blocks != null)
                ignoresLoading = !BlockTraits.anyReactsToLoading(section.blocks);
            if (section.getClass() != ChunkSection.class || section.yPosition != i || section.chunk != chunk)
                areBandsKnown = false;
            // Each section has four of the 64 bits, the lowest section the lowest four.
            if (areBandsKnown) bands |= (long) RandomTickBands.inSection(section.blocks, Blocks.shouldTick) << (i << 2);
        }
        ChunkHooks.of(chunk).btaopt$setIgnoresLoading(ignoresLoading);
        if (areBandsKnown) ChunkHooks.of(chunk).btaopt$setTickBands(bands);
    }

    private static final ThreadLocal<ColumnLightSolver> TEMP_SOLVERS = ThreadLocal.withInitial(ColumnLightSolver::new);

    /**
     * Computes light for columns that have to be saved before their neighbours are finished. We compute it again when they
     * load, so this is only for somebody who opens the world without the mod. Lock held, and no job may be running.
     */
    void solveTemporaryLight(List<Column> columns) {
        if (columns.isEmpty()) return;
        columns.parallelStream().forEach(column -> {
            var chunks = new Chunk[9];
            var lightSources = new int[9][];
            for (int i = 0; i < 9; i++) {
                Column neighbour = column.neighbours[i];
                // In place of a neighbour that is not there, use this column. It probably looks similar.
                boolean exists = neighbour != null && neighbour.hasTerrain();
                chunks[i] = exists ? neighbour.chunk : column.chunk;
                // But without its lights, because they would also light up lava that has to stay dark.
                lightSources[i] = exists ? ColumnLightSolver.findLightSources(chunks[i]) : new int[0];
            }
            byte[][] pages = TEMP_SOLVERS.get().solve(chunks, lightSources, hasSky(), sunlightPage);
            for (int i = 0; i < SECTIONS; i++) column.chunk.getSection(i).lightData = pages[i];
        });
    }
}
