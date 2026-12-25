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
 * Prepares complete columns off the game thread.
 *
 * A column goes through the stages listed in {@link Column}. First it gets its terrain, either generated or
 * read from the save. Then BTA's decorator runs. It may write anywhere in the surrounding 3x3, so a worker
 * reserves all nine columns while it does. Once every column in the 3x3 around C has all of its own
 * neighbours decorated, nothing can write near C any more and its light is solved in one pass. Lit columns
 * are handed to the game thread, which only links them into the world.
 *
 * It follows that a live column is never written by a worker. The remaining exceptions are structures larger
 * than the reserved area. What they place outside travels as {@link DistantWrites}, and the game thread
 * places it if the target is already live.
 *
 * Where to find what: {@link ColumnGraph} knows the columns and picks the next job, {@link ColumnWork} does the
 * jobs, and this class has the lock, hands out the jobs and offers the methods for the game thread. A thread
 * holds {@link #lock} only for bookkeeping, never while it generates, lights, reads or writes a column.
 */
public final class ChunkPipeline implements WorkerPool.Source {
    /** To finish a column, those up to this far from it have to be decorated. */
    public static final int DECORATE_RING = 2;
    /** To finish a column, those up to this far from it need terrain. */
    public static final int TERRAIN_RING = 3;
    /** Finished columns stay this much longer, so turning around costs nothing. */
    private static final int KEEP_DISTANCE = 5;
    /** How long a frame may wait for the lock. */
    private static final long LOCK_WAIT_MICROS = 300;

    private static final long PRUNE_INTERVAL_NANOS = 50_000_000;
    /** Per frame. */
    private static final long PRUNE_NANOS = 300_000;

    private static final int PRUNE_MOST = 128;
    /** After a jump that adds more columns than this, pruning waits for the next frame. */
    private static final int BIG_JUMP = 256;

    final World world;
    /** Null until the pipeline has started, because the world is still being built before that. */
    CaveCarver caves;

    private final ReentrantLock lock = new ReentrantLock();
    /** Signalled when a job has ended while somebody waits for one. */
    private final Condition jobEnded = lock.newCondition();

    // The lock guards the state of these, and everything below that is not final.
    private final SaveBacklog saves = new SaveBacklog();
    private final ColumnGraph graph = new ColumnGraph(saves);
    private final ColumnRecycler recycler = new ColumnRecycler(saves);
    private final ArrayDeque<DistantWrites> writesToLiveColumns = new ArrayDeque<>();

    private final ColumnWork work;

    /** The column that the game waits for. Workers look at this without the lock. */
    private volatile Column urgent;
    /** Workers get no jobs. */
    private boolean paused, closed;
    /** Nobody is interested in the result any more. */
    private boolean abandoned;

    private int runningJobs;
    private boolean saving;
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

    /** For {@link dev.kxnar.bta.startup.WarmUpWorld}, which hands out the jobs itself. Nothing is saved. */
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

    // ---- Handing out jobs. Worker threads.

    @Override
    public boolean work(Worker worker, int kind) {
        Column column = null;
        ColumnJob job;
        Chunk toSave;
        lock.lock();
        try {
            if (paused || closed) return false;
            toSave = pollSave(kind);
            if (toSave != null) {
                saving = true;
                job = ColumnJob.SAVE;
            } else {
                var pick = pick(kind);
                if (pick == null) return false;
                column = pick.column();
                job = pick.job();
                reserve(column, job);
            }
            runningJobs++;
        } finally {
            lock.unlock();
        }
        long start = System.nanoTime();
        try {
            if (toSave != null) work.save(toSave);
            else work.run(job, column, worker);
        } catch (Throwable thrown) {
            fail(thrown);
        } finally {
            jobNanos[job.ordinal()].add(System.nanoTime() - start);
            jobCount[job.ordinal()].increment();
            jobEnded(job);
        }
        return true;
    }

    /** Lock held. A chunk to save if that is what a worker of this kind should do now, or null. */
    private Chunk pollSave(int kind) {
        // BTA writes from one thread, and everybody else would only wait for its lock.
        if (saving) return null;
        return kind == WorkerPool.IDLE || kind == WorkerPool.NORMAL && saves.tooLong() ? saves.poll() : null;
    }

    /** Lock held. */
    private ColumnGraph.Pick pick(int kind) {
        if (kind == WorkerPool.IDLE) return null;
        if (kind == WorkerPool.NORMAL) return graph.pickNearest();
        Column target = urgent;
        return target == null ? null : graph.pickFor(target);
    }

    /** Lock held. Keeps other jobs away from what this one needs. {@link ColumnWork} undoes it. */
    private static void reserve(Column column, ColumnJob job) {
        if (job == ColumnJob.DECORATE) for (Column neighbour : column.neighbours) neighbour.busy = true;
        else column.busy = true;
        if (job == ColumnJob.SOLVE_LIGHT) for (Column neighbour : column.neighbours) neighbour.readers++;
    }

    private void jobEnded(ColumnJob job) {
        lock.lock();
        try {
            runningJobs--;
            if (job == ColumnJob.SAVE) saving = false;
            if (urgent != null || paused || closed) jobEnded.signalAll();
            if (abandoned && runningJobs == 0) forget();
        } finally {
            lock.unlock();
        }
        // The next step towards an urgent column may just have become possible.
        if (urgent != null) WorkerPool.wakeForUrgentJob();
        else WorkerPool.wake();
    }

    private void fail(Throwable thrown) {
        System.getLogger("BTA Optimisations").log(System.Logger.Level.ERROR, "Column pipeline failed", thrown);
        lock.lock();
        try {
            if (failure == null) failure = thrown;
            jobEnded.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** The game thread stops as well if a worker has failed. */
    private void throwIfFailed() {
        if (failure != null) throw new IllegalStateException("Chunk generation failed", failure);
    }

    // ---- For jobs that are running.

    /** Lock held. Hands the writes to whoever may place them. */
    void deliver(DistantWrites writes) {
        Column column = graph.get(writes.x(), writes.z());
        if (column == null) {
            graph.addWritesWithoutColumn(writes);
        } else if (column.stage == LIVE) {
            writesToLiveColumns.add(writes);
        } else {
            if (column.distantWrites == null) column.distantWrites = new ArrayList<>();
            column.distantWrites.add(writes);
            graph.undoLightAround(column);
        }
    }

    /** Terrain for a private copy. Called on a worker in the middle of a decoration. */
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
     * What an ore becomes in each stone, or -1. The map is a list that BTA goes through for every
     * block of a vein, and that was half of the time for a decoration.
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
        boolean shouldPrune = !pruneQueue.isEmpty()
                || needsPruning && (moved || System.nanoTime() - lastPrune >= PRUNE_INTERVAL_NANOS);
        if (!moved && !shouldPrune && started) return;
        if (!started) lock.lock();
        // The next frame tries again.
        else if (!lockBriefly()) return;
        try {
            int before = graph.size();
            if (moved) moveTo(area);
            if (shouldPrune && (!moved || graph.size() - before <= BIG_JUMP)) prune();
        } finally {
            lock.unlock();
        }
        if (!started) {
            // Not from the constructor, because the world is still being built then.
            started = true;
            caves = new CaveCarver(world);
            WorkerPool.join(this);
        } else if (moved) WorkerPool.wake();
    }

    /** Lock held. */
    private void moveTo(LoadArea area) {
        graph.setArea(area);
        ChunkMemoryPool.renderDistanceChanged(area.radius() - 1);
        if (area.hasPlayer()) {
            graph.ensureSquare(area.playerX(), area.playerZ(), area.radius() + TERRAIN_RING);
            if (area.gridX() != area.playerX() || area.gridZ() != area.playerZ())
                graph.ensureSquare(area.gridX(), area.gridZ(), area.radius() + TERRAIN_RING);
        }
        if (area.hasCentre()) graph.ensureSquare(area.centreX(), area.centreZ(), LoadArea.CENTRE_RADIUS + TERRAIN_RING);
        needsPruning = true;
    }

    /**
     * Takes the lock unless that takes longer than a frame can spare. A worker holds it for a few
     * microseconds, but for much longer if its core is taken away from it in the meantime.
     */
    private boolean lockBriefly() {
        try {
            return lock.tryLock(LOCK_WAIT_MICROS, TimeUnit.MICROSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return lock.tryLock();
        }
    }

    /** Lock held. Drops some of the columns that are too far away. */
    private void prune() {
        if (pruneQueue.isEmpty()) findColumnsToPrune();
        if (pruneQueue.isEmpty()) return;
        long deadline = System.nanoTime() + PRUNE_NANOS;
        boolean droppedFinished = false;
        for (int i = 1; i <= PRUNE_MOST && !pruneQueue.isEmpty(); i++) {
            Column column = pruneQueue.remove(pruneQueue.size() - 1);
            if (column.dropped || !tooFar(column)) continue;
            if (column.inUse() || column == urgent) {
                needsPruning = true;
                continue;
            }
            droppedFinished |= column.inFinishedList;
            drop(column);
            if (i % 16 == 0 && System.nanoTime() >= deadline) break;
        }
        if (droppedFinished) graph.tidyFinished();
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

    /** Use this terrain, which somebody already built on, for its column. */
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

    /** The nearest finished column, which belongs to the game thread from now on, or null. */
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

    /** Nobody waits for what {@link #hurry} asked for any more. */
    public void stopHurrying() {
        if (!hurrying || !lockBriefly()) return;
        hurrying = false;
        urgent = null;
        lock.unlock();
    }

    /**
     * Return this column once it is finished. Every worker helps. A tick lets
     * the game draw frames meanwhile, and anybody else waits right here.
     */
    public Column waitFor(int x, int z) {
        long start = System.nanoTime();
        lock.lock();
        try {
            Column column = makeUrgent(x, z);
            while (column.stage < LIT) {
                throwIfFailed();
                if (closed) throw new IllegalStateException("Column requested after close");
                if (TickSlicer.mayWaitAcrossFrames()) {
                    drawFrame();
                    // The game thread may have asked for another one, or moved the area.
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

    /** Lock held, and released meanwhile. */
    private void drawFrame() {
        lock.unlock();
        try {
            TickSlicer.waitOneFrame();
        } finally {
            lock.lock();
        }
    }

    /** Lock held, and released meanwhile. */
    private void awaitJob() {
        try {
            jobEnded.await(100, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            // The caller cannot go on without its column.
        }
    }

    /** Whether live neighbours changed after this column's light was solved: a bit for each of the 3x3 around it. */
    public int staleSides(Column column) {
        int mask = 0;
        for (int i = 0; i < 9; i++) {
            Column neighbour = column.neighbours[i];
            if (i == 4 || neighbour == null || neighbour.stage != LIVE || neighbour.chunk == null) continue;
            if (ChunkHooks.of(neighbour.chunk).btaopt$edits() != column.editCountsWhenLit[i]) mask |= 1 << i;
        }
        return mask;
    }

    /** Hand over ticks from decoration once BTA's own loaded-area test can pass. */
    public void scheduleTicks(Column arrived) {
        for (Column column : arrived.neighbours) {
            if (column == null || column.scheduledTicks == null || column.stage != LIVE) continue;
            if (!neighboursAreLive(column)) continue;
            int[] ticks = column.scheduledTicks.elements();
            int length = column.scheduledTicks.size();
            column.scheduledTicks = null;
            for (int i = 0; i < length; i += 4) {
                tickPos.set(ticks[i], ticks[i + 1], ticks[i + 2]);
                var block = Blocks.blocksList[ticks[i + 3] & BlockCells.ID_MASK];
                if (block != null) world.scheduleBlockUpdate(tickPos, block, ticks[i + 3] >>> BlockCells.ID_BITS);
            }
        }
    }

    private static boolean neighboursAreLive(Column column) {
        for (Column neighbour : column.neighbours) if (neighbour == null || neighbour.stage != LIVE) return false;
        return true;
    }

    /** Places what structures have left for live columns, until the deadline has passed. */
    public void placeDistantWrites(long deadline) {
        while (!writesToLiveColumns.isEmpty()) {
            DistantWrites writes;
            Column column;
            lock.lock();
            try {
                writes = writesToLiveColumns.poll();
                if (writes == null) return;
                column = graph.get(writes.x(), writes.z());
                if (column == null || column.stage != LIVE) {
                    deliver(writes);
                    continue;
                }
            } finally {
                lock.unlock();
            }
            writes.placeInWorld(world, column.chunk);
            if (System.nanoTime() >= deadline) return;
        }
    }

    // ---- Columns that leave the world.

    /**
     * The game thread has unlinked this column. Keep it in memory for a while, but
     * out of the workers' reach until BTA's own lists have let go of its contents.
     */
    public void retire(int x, int z) {
        lock.lock();
        try {
            Column column = graph.get(x, z);
            if (column == null || column.stage != LIVE) return;
            // Queued light updates are dropped with the column. Solve it again if it returns.
            column.lightSources = null;
            if (UnlitLava.of(column.chunk) != null)
                UnlitLava.find(column.chunk, ColumnLightSolver.findLightSources(column.chunk));
            column.busy = true;
            retired.add(column);
            graph.setStage(column, DECORATED);
            needsPruning = true;
        } finally {
            lock.unlock();
        }
    }

    /** Nothing on the game thread refers to retired columns any more. */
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

    /** Queue a live or just unloaded column for the save thread without waiting for it. */
    public void saveLater(Chunk chunk) {
        lock.lock();
        try {
            saves.addUnlessWaiting(chunk);
        } finally {
            lock.unlock();
        }
        WorkerPool.wake();
    }

    /**
     * Write every column that only exists here. Used before BTA's own full save,
     * so a save taken at any time contains whole trees and structures.
     */
    public void flush(ChunkGenerator generator) {
        var pending = new ArrayList<Chunk>();
        List<DistantWrites> homeless;
        lock.lock();
        try {
            paused = true;
            awaitRunningJobs();
            saves.drainTo(pending);
            collectModified(pending);
            homeless = graph.takeWritesWithoutTerrain();
        } finally {
            lock.unlock();
        }
        try {
            // Before anything enters BTA's queue. The caller may hold the lock
            // that the writer needs, and then a queued column cannot be read back.
            placeInSavedColumns(homeless, pending, generator);
            for (Chunk chunk : pending) {
                chunk.isModified = false;
                work.save(chunk);
            }
        } finally {
            lock.lock();
            try {
                paused = false;
            } finally {
                lock.unlock();
            }
            WorkerPool.wake();
        }
    }

    /** Lock held, and released meanwhile. Only ends if workers get no new jobs. */
    private void awaitRunningJobs() {
        while (runningJobs != 0) jobEnded.awaitUninterruptibly();
    }

    /** Lock held. Adds the columns that differ from the save and that the game does not know yet. */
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
    private void placeInSavedColumns(List<DistantWrites> homeless, List<Chunk> pending, ChunkGenerator generator) {
        var targets = new HashMap<Long, Chunk>();
        for (Chunk chunk : pending) targets.put(ColumnGraph.key(chunk.pos.x, chunk.pos.z), chunk);
        for (DistantWrites writes : homeless) {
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

    /** Stop taking work and wait for running jobs. Columns stay available for {@link #flush}. */
    public void close() {
        WorkerPool.leave(this);
        lock.lock();
        try {
            if (closed) return;
            closed = true;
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
            closed = abandoned = true;
            if (runningJobs == 0) forget();
        } finally {
            lock.unlock();
        }
    }

    /** Drops every column. BTA does this when it leaves a world, before it closes it. */
    public void forget() {
        lock.lock();
        try {
            boolean before = paused;
            paused = true;
            awaitRunningJobs();
            ChunkMemoryPool.retireAll(graph.all());
            if (caves != null) {
                caves.release();
                caves = null;
            }
            graph.clear();
            recycler.clear();
            pruneQueue.clear();
            paused = before;
        } finally {
            lock.unlock();
        }
    }

    // ---- For people.

    /** Why a column is not live yet. */
    public String describe(int x, int z) {
        Column column = graph.get(x, z);
        return column == null ? "none" : column.toString();
    }

    /** For the debug screen. */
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
