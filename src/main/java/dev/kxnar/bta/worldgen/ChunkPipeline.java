package dev.kxnar.bta.worldgen;

import static dev.kxnar.bta.worldgen.Column.DECORATED;
import static dev.kxnar.bta.worldgen.Column.EMPTY;
import static dev.kxnar.bta.worldgen.Column.LIT;
import static dev.kxnar.bta.worldgen.Column.LIVE;
import static dev.kxnar.bta.worldgen.Column.TERRAIN;

import dev.kxnar.bta.lighting.ColumnLightSolver;
import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.lighting.UnlitLava;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.save.SaveThread;
import dev.kxnar.bta.threads.Worker;
import dev.kxnar.bta.threads.WorkerPool;
import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkHooks;
import dev.kxnar.bta.world.ChunkMemoryPool;
import dev.kxnar.bta.world.ChunkMemoryPool.RetiredColumn;
import it.unimi.dsi.fastutil.ints.Int2IntArrayMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.save.DimensionData;

/**
 * Prepares complete columns on worker threads.
 *
 * <p>A column goes through the stages listed in {@link Column}:
 *
 * <ol>
 *   <li>It gets its terrain, either generated or read from the save.
 *   <li>BTA's decorator runs. It may write to all eight neighbours, so a worker reserves those too while it does.
 *   <li>Its light is computed, but only once nobody can write to it or its neighbours any more. That is when all columns up
 *       to two away are decorated.
 *   <li>The game thread puts it into the world. It is "live" then, and workers never write to it again.
 * </ol>
 *
 * <p>Some structures are larger than the reserved 3x3 columns. What they place outside becomes {@link DistantWrites}, and
 * if the target is already live, the game thread places it.
 *
 * <p>{@link ColumnGraph} knows the columns and picks the next job. {@link ColumnWork} does the jobs. This class has the
 * lock, hands out the jobs and has the methods for the game thread. A thread holds {@link #lock} only for bookkeeping,
 * never while it generates, lights, reads or writes a column. Methods marked "Lock held" need it.
 */
public final class ChunkPipeline implements WorkerPool.Source {
    /** Before a column can be lit, all columns up to this far from it have to be decorated. */
    public static final int DECORATE_RING = 2;
    /** Before a column can be lit, all columns up to this far from it need terrain. */
    public static final int TERRAIN_RING = 3;
    /** Columns stay in memory until they are this much too far away, so that turning around costs nothing. */
    private static final int KEEP_DISTANCE = 5;

    private static final long LOCK_WAIT_PER_FRAME_MICROS = 300;

    private static final long PRUNE_INTERVAL_NANOS = 50_000_000;
    private static final long PRUNING_PER_FRAME_NANOS = 300_000;
    private static final int MAX_PRUNED_PER_FRAME = 128;
    /** After a jump that adds more columns than this, pruning waits for the next frame. */
    private static final int BIG_JUMP = 256;

    final World world;
    /** Null until the first {@link #follow}, because the constructor of the world is still running before that. */
    CaveCarver caves;

    private final ReentrantLock lock = new ReentrantLock();
    /** Signalled when a job has ended while somebody waits for one. */
    private final Condition jobEnded = lock.newCondition();

    // Only use these, and everything below that is not final, while holding the lock.
    private final SaveBacklog saves = new SaveBacklog();
    private final ColumnGraph graph = new ColumnGraph(saves);
    private final ColumnRecycler recycler = new ColumnRecycler(saves);
    private final ArrayDeque<DistantWrites> writesToLiveColumns = new ArrayDeque<>();
    private volatile boolean hasWritesToLiveColumns;

    private final ColumnWork work;

    /** The column that the game waits for. Workers look at this without the lock. */
    private volatile Column urgent;
    /** While either is true, workers get no jobs. */
    private boolean isPaused, isClosed;
    /** Whoever ends the last job has to clean up. */
    private boolean isAbandoned;

    private int runningJobs;
    private boolean isSaving;
    private volatile Throwable failure;

    private final LongAdder[] jobNanos = adders(), jobCount = adders();
    private long waitCount, waitNanos;

    // Only for the game thread.
    private boolean started, hurrying;
    private boolean needsPruning;
    private long lastPrune;
    private final ArrayList<Column> pruneQueue = new ArrayList<>();
    private final ArrayList<Column> retired = new ArrayList<>();
    private final TilePos tickPos = new TilePos();

    public ChunkPipeline(World world, ChunkLoader storage, byte[] sunlightPage) {
        this.world = world;
        work = new ColumnWork(this, storage, sunlightPage, lock, graph, saves, recycler);
    }

    private static LongAdder[] adders() {
        var adders = new LongAdder[ColumnJob.values().length];
        for (int i = 0; i < adders.length; i++) adders[i] = new LongAdder();
        return adders;
    }

    /** For {@link dev.kxnar.bta.startup.WarmUpWorld}, which calls {@link #work} itself. Nothing is saved. */
    public static ChunkPipeline forWarmUp(World world, int radius) {
        var pipeline = new ChunkPipeline(world, new NoStorage(), SharedLightPages.sunlit());
        pipeline.started = true;
        pipeline.caves = new CaveCarver(world);
        pipeline.follow(new LoadArea(true, 0, 0, 0, 0, radius, false, 0, 0));
        return pipeline;
    }

    private static final class NoStorage implements ChunkLoader {
        @Override
        public Chunk loadChunk(World world, int x, int z) {
            return null;
        }

        @Override
        public void saveChunk(World world, Chunk chunk) {}

        @Override
        public boolean chunkExists(World world, int x, int z) {
            return false;
        }

        @Override
        public boolean isSaving() {
            return false;
        }
    }

    /** A provider without columns. */
    public static ChunkProvider emptyProvider() {
        return new WorkerChunkProvider();
    }

    DimensionData dimensionData() {
        return world.getDimensionData();
    }

    // ---- Handing out jobs, for worker threads.

    @Override
    public boolean work(Worker worker, int kind) {
        if (kind == WorkerPool.URGENT && urgent == null) return false;
        Column column = null;
        ColumnJob job;
        Chunk toSave;
        lock.lock();
        try {
            if (isPaused || isClosed || failure != null) return false;
            toSave = pollSave(kind);
            if (toSave != null) {
                isSaving = true;
                job = ColumnJob.SAVE;
            } else {
                var pick = pick(kind);
                if (pick == null) return false;
                column = pick.column();
                job = pick.job();
                graph.reserve(column, job);
            }
            runningJobs++;
        } finally {
            lock.unlock();
        }
        long start = System.nanoTime();
        try {
            if (toSave != null) work.save(toSave);
            else work.run(job, column, worker);
            jobNanos[job.ordinal()].add(System.nanoTime() - start);
            jobCount[job.ordinal()].increment();
        } catch (Throwable thrown) {
            fail(thrown);
        } finally {
            // LongAdder and logging can both allocate. Even a failed job must release the save barrier.
            jobEnded(job);
        }
        return true;
    }

    /** Lock held. The next chunk to save, or null if other work is more important. */
    private Chunk pollSave(int kind) {
        // A second worker would only wait, because BTA has one lock for all writes.
        if (isSaving) return null;
        boolean shouldSave = kind == WorkerPool.IDLE || kind == WorkerPool.NORMAL && saves.isTooLong();
        return shouldSave ? saves.poll() : null;
    }

    /** Lock held. */
    private ColumnGraph.Pick pick(int kind) {
        if (kind == WorkerPool.IDLE) return null;
        if (kind == WorkerPool.NORMAL) return graph.pickNearest();
        Column target = urgent;
        return target == null ? null : graph.pickFor(target);
    }

    private void jobEnded(ColumnJob job) {
        lock.lock();
        try {
            runningJobs--;
            if (job == ColumnJob.SAVE) isSaving = false;
            if (urgent != null || isPaused || isClosed) jobEnded.signalAll();
            if (isAbandoned && runningJobs == 0) forget(true);
        } finally {
            lock.unlock();
        }
        // This worker will look for another job itself. One helper can pick up newly unblocked work.
        if (urgent != null) WorkerPool.wakeForUrgentJob();
        else WorkerPool.wakeOne();
    }

    private void fail(Throwable thrown) {
        // Even acquiring a contended lock can require an allocation.
        if (failure == null) failure = thrown;
        lock.lock();
        try {
            jobEnded.signalAll();
        } finally {
            lock.unlock();
        }
        System.getLogger("BTA Optimisations").log(System.Logger.Level.ERROR, "Column pipeline failed", thrown);
    }

    /** Lets the game crash with the exception of the worker. Otherwise it would wait for columns forever. */
    private void throwIfFailed() {
        if (failure != null) throw new IllegalStateException("Chunk generation failed", failure);
        SaveThread.checkFailure();
    }

    // ---- For running jobs.

    /** Lock held. Passes the writes on to whoever may place them. */
    void deliver(DistantWrites writes) {
        Column column = graph.get(writes.x(), writes.z());
        if (column == null) {
            graph.addWritesWithoutColumn(writes);
        } else if (column.stage == LIVE) {
            writesToLiveColumns.add(writes);
            hasWritesToLiveColumns = true;
        } else {
            if (column.distantWrites == null) column.distantWrites = new ArrayList<>();
            column.distantWrites.add(writes);
            graph.undoLightAround(column);
        }
    }

    /** The terrain of any column, for a decorator that looks further than it should. Only read it. */
    Chunk terrainAt(WorkerWorld workerWorld, int x, int z) {
        lock.lock();
        try {
            Column column = graph.get(x, z);
            if (column != null && column.hasTerrain()) return column.chunk;
        } finally {
            lock.unlock();
        }
        Chunk chunk = work.load(x, z);
        return chunk != null ? chunk : workerWorld.generator.generate(x, z);
    }

    private final Map<Int2IntArrayMap, short[]> oreVariants = new IdentityHashMap<>();

    /**
     * What an ore becomes in each kind of stone, by the id of the stone, or -1. BTA searches the map for every block of a
     * vein, entry by entry, and half of the time for a decoration went into that.
     */
    short[] oreVariants(Int2IntArrayMap map) {
        synchronized (oreVariants) {
            return oreVariants.computeIfAbsent(map, unused -> {
                var table = new short[BlockCells.ID_COUNT];
                for (int id = 0; id < table.length; id++) table[id] = (short) (map.containsKey(id) ? map.get(id) : -1);
                return table;
            });
        }
    }

    // ---- Following the player. Everything from here on is for the game thread.

    /** Called in every frame with what should be loaded now. The first call starts the workers. */
    public void follow(LoadArea area) {
        throwIfFailed();
        // Only this thread writes the area, so reading it needs no lock.
        boolean moved = !area.equals(graph.area());
        boolean shouldPrune =
                !pruneQueue.isEmpty() || needsPruning && System.nanoTime() - lastPrune >= PRUNE_INTERVAL_NANOS;
        if (!moved && !shouldPrune && started) return;
        if (!started) lock.lock();
        else if (!lockBriefly()) return; // The next frame tries again.
        try {
            int before = graph.size();
            if (moved) moveTo(area);
            // A tick and the renderer can both follow the player in the teleport frame. Wait until the next
            // tick to scan the old area, when some of its live columns will actually be free to drop.
            if (moved && graph.size() - before > BIG_JUMP) lastPrune = System.nanoTime();
            else if (shouldPrune) prune();
        } finally {
            lock.unlock();
        }
        if (!started) {
            started = true;
            caves = new CaveCarver(world);
            WorkerPool.join(this);
        } else if (moved) WorkerPool.wake();
    }

    /** Lock held. */
    private void moveTo(LoadArea area) {
        ChunkMemoryPool.renderDistanceChanged(area.radius() - 1);
        graph.setArea(area);
        needsPruning = true;
    }

    /**
     * Takes the lock, or returns false if a frame cannot wait that long. Workers only hold it for microseconds, unless Linux
     * takes the processor away from one that has it.
     */
    private boolean lockBriefly() {
        try {
            return lock.tryLock(LOCK_WAIT_PER_FRAME_MICROS, TimeUnit.MICROSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return lock.tryLock();
        }
    }

    /** Lock held. Drops columns that are too far away, but only as many as a frame has time for. */
    private void prune() {
        if (pruneQueue.isEmpty()) findColumnsToPrune();
        if (pruneQueue.isEmpty()) return;
        long deadline = System.nanoTime() + PRUNING_PER_FRAME_NANOS;
        for (int i = 1; i <= MAX_PRUNED_PER_FRAME && !pruneQueue.isEmpty(); i++) {
            Column column = pruneQueue.remove(pruneQueue.size() - 1);
            if (column.dropped || !tooFar(column)) continue;
            if (column.inUse() || column == urgent) {
                needsPruning = true;
                continue;
            }
            drop(column);
            if (i % 16 == 0 && System.nanoTime() >= deadline) break;
        }
    }

    private void findColumnsToPrune() {
        lastPrune = System.nanoTime();
        needsPruning = false;
        for (Column column : graph.all()) {
            if (!tooFar(column)) continue;
            if (column.inUse() || column == urgent) needsPruning = true;
            else pruneQueue.add(column);
        }
    }

    private boolean tooFar(Column column) {
        var area = graph.area();
        return area.distance(column.x, column.z) > area.limit() + TERRAIN_RING + KEEP_DISTANCE;
    }

    /** Lock held. */
    private void drop(Column column) {
        boolean hasTerrain = column.hasTerrain();
        graph.remove(column);
        if (!hasTerrain) return;
        Chunk chunk = column.chunk;
        if (chunk.isModified && !chunk.neverSave) {
            ColumnWork.setOwner(chunk, world, false);
            saves.add(chunk);
        }
        recycler.add(new RetiredColumn(column.x, column.z, chunk, null));
    }

    /** Uses this terrain for its column, because BTA has already built something on it. */
    public void adopt(Chunk chunk) {
        lock.lock();
        try {
            Column column = graph.ensure(chunk.pos.x, chunk.pos.z);
            if (column.stage != EMPTY || column.busy) return;
            column.chunk = chunk;
            chunk.isModified = true;
            graph.setStage(column, TERRAIN);
        } finally {
            lock.unlock();
        }
    }

    // ---- Taking finished columns.

    /** The nearest finished column, or null. It belongs to the game thread from now on. */
    public Column takeFinished() {
        throwIfFailed();
        if (graph.noneFinished() || !lockBriefly()) return null;
        try {
            throwIfFailed();
            return graph.takeNearestFinished();
        } finally {
            lock.unlock();
        }
    }

    /** Lock held. Has every worker help with this column. */
    private Column makeUrgent(int x, int z) {
        graph.ensureSquare(x, z, TERRAIN_RING);
        Column column = graph.get(x, z);
        urgent = column;
        WorkerPool.wakeForUrgentJob();
        return column;
    }

    /** Has every worker help with this column, but does not wait for it. */
    public void hurry(int x, int z) {
        if (!lockBriefly()) return;
        try {
            hurrying = true;
            Column column = graph.get(x, z);
            if (column != null && column.stage >= LIT) urgent = null;
            else if (column == null || column != urgent) makeUrgent(x, z);
        } finally {
            lock.unlock();
        }
    }

    /** Ends the last {@link #hurry}. */
    public void stopHurrying() {
        if (!hurrying || !lockBriefly()) return;
        hurrying = false;
        urgent = null;
        lock.unlock();
    }

    /**
     * Waits until this column is finished and returns it. Every worker helps. If a tick waits, the game goes on drawing
     * frames.
     */
    public Column waitFor(int x, int z) {
        long start = System.nanoTime();
        lock.lock();
        try {
            Column column = makeUrgent(x, z);
            while (column.stage < LIT) {
                throwIfFailed();
                if (isClosed) throw new IllegalStateException("Column requested after close");
                if (TickSlicer.mayWaitAcrossFrames()) {
                    drawFrame();
                    // The frame may have asked for another column, or moved the area so that this one was dropped.
                    if (urgent != column || column.dropped) column = makeUrgent(x, z);
                } else awaitJob();
            }
            waitCount++;
            needsPruning = true;
            if (column.stage != LIVE) graph.takeFinished(column);
            return column;
        } finally {
            urgent = null;
            waitNanos += System.nanoTime() - start;
            lock.unlock();
        }
    }

    /** Lock held, but not while the frame is drawn. */
    private void drawFrame() {
        lock.unlock();
        try {
            TickSlicer.waitOneFrame();
        } finally {
            lock.lock();
        }
    }

    /** Lock held, but not while waiting. */
    private void awaitJob() {
        try {
            jobEnded.await(100, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            // The caller cannot go on without its column.
        }
    }

    /**
     * Which live neighbours have changed since the light of this column was computed. Bit i stands for
     * {@code column.neighbours[i]}. These go row by row from the north-west, so the bits are:
     *
     * <pre>
     *            north
     *         0    1    2
     *   west  3  (this) 5  east
     *         6    7    8
     *            south
     * </pre>
     */
    public int staleSides(Column column) {
        int mask = 0;
        for (int i = 0; i < 9; i++) {
            Column neighbour = column.neighbours[i];
            boolean isItself = i == 4;
            if (isItself || neighbour == null || neighbour.stage != LIVE || neighbour.chunk == null) continue;
            if (ChunkHooks.of(neighbour.chunk).btaopt$edits() != column.editCountsWhenLit[i]) mask |= 1 << i;
        }
        return mask;
    }

    /**
     * Schedules the block ticks that the decorator asked for. BTA only accepts them where all neighbours are loaded, so the
     * arrival of a column can make this possible for each of its neighbours.
     */
    public void scheduleTicks(Column arrived) {
        for (Column column : arrived.neighbours) {
            if (column == null || column.scheduledTicks == null || column.stage != LIVE) continue;
            if (!neighboursAreLive(column)) continue;
            int[] ticks = column.scheduledTicks.elements();
            int length = column.scheduledTicks.size();
            column.scheduledTicks = null;
            // Each tick is four numbers: x, y, z, and the block id with the delay above it.
            for (int i = 0; i < length; i += 4) {
                tickPos.set(ticks[i], ticks[i + 1], ticks[i + 2]);
                var block = Blocks.blocksList[ticks[i + 3] & BlockCells.ID_MASK];
                int delay = ticks[i + 3] >>> BlockCells.ID_BITS;
                if (block != null) world.scheduleBlockUpdate(tickPos, block, delay);
            }
        }
    }

    private static boolean neighboursAreLive(Column column) {
        for (Column neighbour : column.neighbours) if (neighbour == null || neighbour.stage != LIVE) return false;
        return true;
    }

    /** Places {@link DistantWrites} in live columns, until the deadline has passed. */
    public void placeDistantWrites(long deadline) {
        // Even a full frame must make progress on structures that cross column boundaries.
        boolean first = true;
        while (hasWritesToLiveColumns) {
            if (!first && System.nanoTime() >= deadline) return;
            first = false;
            DistantWrites writes;
            Column column;
            if (!lockBriefly()) return;
            try {
                writes = writesToLiveColumns.poll();
                if (writes == null) {
                    hasWritesToLiveColumns = false;
                    return;
                }
                hasWritesToLiveColumns = !writesToLiveColumns.isEmpty();
                column = graph.get(writes.x(), writes.z());
                if (column == null || column.stage != LIVE) {
                    deliver(writes);
                    continue;
                }
            } finally {
                lock.unlock();
            }
            writes.placeInWorld(world, column.chunk);
        }
    }

    // ---- Columns that leave the world.

    /**
     * To be called when a column has been taken out of the world. It stays in memory for a while in case the player comes
     * back, but workers do not touch it until {@link #releaseRetired}.
     */
    public void retire(Chunk chunk, boolean needsSave) {
        // Scanning for unlit lava runs before taking the pipeline lock so workers are not blocked by it.
        if (UnlitLava.of(chunk) != null) UnlitLava.find(chunk, ColumnLightSolver.findLightSources(chunk));
        boolean wake = false;
        lock.lock();
        try {
            if (needsSave) wake = queueSave(chunk);
            Column column = graph.get(chunk.pos.x, chunk.pos.z);
            if (column == null || column.stage != LIVE) return;
            // It may have left with light updates still to be done, so its light is computed again if it comes back.
            column.lightSources = null;
            column.busy = true;
            retired.add(column);
            graph.setStage(column, DECORATED);
            needsPruning = true;
        } finally {
            lock.unlock();
            if (wake) WorkerPool.wakeOne();
        }
    }

    /** To be called once the lists of the world have let go of everything in the retired columns. */
    public void releaseRetired() {
        if (retired.isEmpty()) return;
        lock.lock();
        try {
            for (Column column : retired) column.busy = false;
            retired.clear();
        } finally {
            lock.unlock();
        }
        WorkerPool.wake();
    }

    // ---- Saving.

    /** Has a worker save this column at some point. */
    public void saveLater(Chunk chunk) {
        lock.lock();
        try {
            if (!queueSave(chunk)) return;
        } finally {
            lock.unlock();
        }
        WorkerPool.wakeOne();
    }

    /** Lock held. Only the first queued save needs to wake a worker. */
    private boolean queueSave(Chunk chunk) {
        boolean wake = !isSaving && saves.size() == 0;
        saves.addUnlessWaiting(chunk);
        return wake && saves.size() != 0;
    }

    /**
     * Saves every column that BTA does not know about, before it saves all others. So trees and structures at the border
     * are whole in the save.
     */
    public void flush(ChunkGenerator generator) {
        var pending = new ArrayList<Chunk>();
        List<DistantWrites> writesWithoutTerrain;
        lock.lock();
        try {
            isPaused = true;
            awaitRunningJobs();
            saves.drainTo(pending);
            collectModified(pending);
            writesWithoutTerrain = graph.takeWritesWithoutTerrain();
        } finally {
            lock.unlock();
        }
        try {
            // This reads columns from the save, so it has to come before the first save. The caller may hold a lock
            // that BTA's writer needs, and reading a column that waits for the writer would never end.
            placeInSavedColumns(writesWithoutTerrain, pending, generator);
            for (Chunk chunk : pending) {
                chunk.isModified = false;
                work.save(chunk);
            }
        } finally {
            lock.lock();
            try {
                isPaused = false;
            } finally {
                lock.unlock();
            }
            WorkerPool.wake();
        }
    }

    /** Lock held, but not while waiting. Make sure that workers get no new jobs, or this never ends. */
    private void awaitRunningJobs() {
        boolean interrupted = false;
        try {
            while (runningJobs != 0) {
                throwIfFailed();
                try {
                    // A failed save thread cannot signal this pipeline's condition.
                    jobEnded.await(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            throwIfFailed();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    /** Lock held. Adds the columns that differ from the save and are not live. */
    private void collectModified(List<Chunk> pending) {
        var unlit = new ArrayList<Column>();
        for (Column column : graph.all()) {
            Chunk chunk = column.chunk;
            if (column.stage == LIVE || !column.hasTerrain() || chunk.neverSave) continue;
            ColumnWork.setOwner(chunk, world, false);
            if (column.distantWrites != null) {
                for (DistantWrites writes : column.distantWrites) writes.applyTo(chunk);
                column.distantWrites = null;
                column.lightSources = null;
            }
            if (!chunk.isModified) continue;
            chunk.isModified = false;
            pending.add(chunk);
            if (column.stage < LIT) unlit.add(column);
        }
        work.solveTemporaryLight(unlit);
    }

    /** Places the writes in {@code pending}, and adds the columns that are missing there. */
    private void placeInSavedColumns(List<DistantWrites> allWrites, List<Chunk> pending, ChunkGenerator generator) {
        var targets = new HashMap<Long, Chunk>();
        for (Chunk chunk : pending) targets.put(ColumnGraph.key(chunk.pos.x, chunk.pos.z), chunk);
        for (DistantWrites writes : allWrites) {
            Chunk target = targets.computeIfAbsent(ColumnGraph.key(writes.x(), writes.z()), unused -> {
                Chunk chunk = work.load(writes.x(), writes.z());
                if (chunk == null) chunk = generator.generate(writes.x(), writes.z());
                pending.add(chunk);
                return chunk;
            });
            writes.applyTo(target);
        }
    }

    // ---- The end.

    /** Waits for the running jobs and starts no more. {@link #flush} still works after this. */
    public void close() {
        WorkerPool.leave(this);
        lock.lock();
        try {
            if (isClosed) return;
            isClosed = true;
            awaitRunningJobs();
        } finally {
            lock.unlock();
        }
        System.out.println(stats() + " open=" + graph.unfinishedCount() + " lit=" + graph.finishedCount() + " outbox="
                + saves.size() + " " + graph.area());
    }

    /** Drops everything without saving. Jobs that are running finish on their own. */
    public void abandon() {
        lock.lock();
        try {
            isClosed = isAbandoned = true;
            if (runningJobs == 0) forget(true);
        } finally {
            lock.unlock();
        }
    }

    /** Drops every column without saving. BTA does this when it leaves a world, before it closes it. */
    public void forget(boolean recycleChunks) {
        lock.lock();
        try {
            boolean wasPaused = isPaused;
            isPaused = true;
            awaitRunningJobs();
            if (recycleChunks) ChunkMemoryPool.retireAll(graph.all());
            if (caves != null) {
                caves.release();
                caves = null;
            }
            graph.clear();
            retired.clear();
            writesToLiveColumns.clear();
            hasWritesToLiveColumns = false;
            recycler.clear();
            pruneQueue.clear();
            isPaused = wasPaused;
        } finally {
            lock.unlock();
        }
    }

    // ---- For the debug screen and the log.

    /** Why a column is not live yet. */
    public String describe(int x, int z) {
        Column column = graph.get(x, z);
        return column == null ? "none" : column.toString();
    }

    public String summary() {
        lock.lock();
        try {
            return "Preparing: " + graph.unfinishedCount() + ", Ready: " + graph.finishedCount() + ", Saving: "
                    + saves.size();
        } finally {
            lock.unlock();
        }
    }

    private String stats() {
        var line = new StringBuilder("PIPELINE workers=" + WorkerPool.SIZE);
        for (var job : ColumnJob.values()) {
            long count = jobCount[job.ordinal()].sum(), nanos = jobNanos[job.ordinal()].sum();
            line.append(' ').append(job.label).append('=').append(count);
            if (count != 0) line.append('@').append(nanos / count / 1000).append("us");
        }
        return line + " demands=" + waitCount + " waited=" + waitNanos / 1_000_000 + "ms";
    }
}
