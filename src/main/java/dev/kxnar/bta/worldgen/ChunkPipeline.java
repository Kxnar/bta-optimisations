package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.lighting.ColumnLightSolver;
import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.lighting.UnlitLava;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.save.ChunkSaveBatch;
import dev.kxnar.bta.threads.Worker;
import dev.kxnar.bta.threads.WorkerPool;
import dev.kxnar.bta.world.ChunkHooks;
import dev.kxnar.bta.world.ChunkMemoryPool;
import dev.kxnar.bta.world.RandomTickBands;
import it.unimi.dsi.fastutil.ints.Int2IntArrayMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.save.DimensionData;

/**
 * Prepares complete columns off the game thread.
 *
 * A column goes through four stages. RAW has terrain, either generated or read
 * from the save. DECORATED has run BTA's decorator, which may write anywhere in
 * the surrounding 3x3, so a worker holds all nine columns while it runs. Once
 * every column in the 3x3 around C has all of its own neighbours decorated,
 * nothing can write near C any more and its light is solved in one pass. LIT
 * columns are handed to the game thread, which only links them into the world.
 *
 * It follows that a live column is never written by a worker. The remaining
 * exceptions are structures larger than the held area. Those writes travel as
 * a Spill and the game thread places them if the target is already live.
 */
public final class ChunkPipeline implements WorkerPool.Source {
    static final int NEW = 0, RAW = 1, DECORATED = 2, LIT = 3, LIVE = 4;
    /** Columns past the loaded square that decoration and light need. */
    public static final int DECORATE_RING = 2, RAW_RING = 3;
    /** Finished columns stay this much longer, so turning around costs nothing. */
    private static final int KEEP = 5;

    public static final class Cell {
        public final int x, z;
        final Cell[] near = new Cell[9];
        public Chunk chunk;
        int stage, raws, settled, finals, readers, slot = -1;
        boolean busy, listed, dropped;
        /** Highest block around that had dark lava next to it when this column was lit, or -1. See {@link UnlitLava}. */
        int dark = -1;

        long rank;
        int[] lamps;
        int lampEdits;
        final int[] seen = new int[9];
        List<DistantWrites> spills;
        /** Packed pending ticks from decoration: [x, y, z, delay<<14 | blockId]. */
        IntArrayList ticks;

        Cell(int x, int z) {
            this.x = x;
            this.z = z;
            near[4] = this;
        }

        public Chunk chunk() {
            return chunk;
        }
    }

    final World world;
    CaveCarver caves;
    private final ChunkLoader storage;
    private final byte[] sun;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final Long2ObjectOpenHashMap<Cell> cells = new Long2ObjectOpenHashMap<>(8192);
    /** Everything below LIT that has terrain. */
    private final ArrayList<Cell> open = new ArrayList<>();
    /**
     * Columns without terrain, nearest last once {@link #sorted}. Most of a new view is in
     * here, and going through all of it for each job kept the lock from everybody else.
     * Entries that got their terrain or were dropped stay until they come up.
     */
    private final ArrayList<Cell> bare = new ArrayList<>();

    private boolean sorted;
    private int bared;
    private final ArrayList<Cell> lit = new ArrayList<>();
    private final Long2ObjectOpenHashMap<List<DistantWrites>> orphans = new Long2ObjectOpenHashMap<>();
    private final ArrayDeque<DistantWrites> liveSpills = new ArrayDeque<>();
    private final ArrayDeque<Chunk> outbox = new ArrayDeque<>();
    private final Long2ObjectOpenHashMap<Chunk> leaving = new Long2ObjectOpenHashMap<>();
    private volatile Cell urgent;
    private boolean paused, closed, focused, saving;
    private int active;
    private int cx, cz, gx, gz, reach = -1, ox, oz;
    private boolean origin;
    private volatile Throwable failure;

    private final LongAdder[] nanos = {
        new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder()
    };
    private final LongAdder[] jobs = {
        new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder()
    };
    private long demands, demandNanos;

    public ChunkPipeline(World world, ChunkLoader storage, byte[] sun) {
        this.world = world;
        this.storage = storage;
        this.sun = sun;
    }

    /** A pipeline around the origin that nobody plays in. The caller hands out its jobs. */
    public static ChunkPipeline offstage(World world, int reach) {
        var p = new ChunkPipeline(
                world,
                new ChunkLoader() {
                    @Override
                    public Chunk loadChunk(World w, int x, int z) {
                        return null;
                    }

                    @Override
                    public void saveChunk(World w, Chunk c) {}

                    @Override
                    public boolean chunkExists(World w, int x, int z) {
                        return false;
                    }

                    @Override
                    public boolean isSaving() {
                        return false;
                    }
                },
                SharedLightPages.sunlight());
        p.joined = true;
        p.caves = new CaveCarver(world);
        p.focus(true, 0, 0, 0, 0, reach, false, 0, 0);
        return p;
    }

    /** A provider without columns. */
    public static ChunkProvider nothing() {
        return new WorkerChunkProvider();
    }

    /** Drop everything without saving. Jobs that are running finish on their own. */
    public void abandon() {
        lock.lock();
        try {
            closed = abandoned = true;
            if (active == 0) forget();
        } finally {
            lock.unlock();
        }
    }

    private boolean abandoned;

    DimensionData dimensionData() {
        return world.getDimensionData();
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    // ---- Topology. Lock held.

    private Cell ensure(int x, int z) {
        long at = key(x, z);
        Cell cell = cells.get(at);
        if (cell != null) return cell;
        cell = new Cell(x, z);
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++) {
                if ((dx | dz) == 0) continue;
                Cell n = cells.get(key(x + dx, z + dz));
                if (n == null) continue;
                int i = (dz + 1) * 3 + dx + 1;
                cell.near[i] = n;
                n.near[8 - i] = cell;
                if (n.stage >= RAW) cell.raws++;
                if (n.stage >= DECORATED) cell.settled++;
                if (n.settled == 9) cell.finals++;
            }
        cell.spills = orphans.remove(at);
        cells.put(at, cell);
        list(cell);
        return cell;
    }

    private void remove(Cell cell) {
        stage(cell, NEW);
        unlist(cell);
        cell.dropped = true;
        for (int i = 0; i < 9; i++) if (i != 4 && cell.near[i] != null) cell.near[i].near[8 - i] = null;
        cells.remove(key(cell.x, cell.z));
        if (cell.spills != null)
            orphans.computeIfAbsent(key(cell.x, cell.z), k -> new ArrayList<>()).addAll(cell.spills);
    }

    /** In {@link #bare}, which has no positions. */
    private static final int BARE = -2;

    private void list(Cell cell) {
        if (cell.stage == NEW) {
            if (cell.slot == BARE) return;
            unlist(cell);
            cell.slot = BARE;
            bare.add(cell);
            bared++;
            sorted = false;
            return;
        }
        if (cell.slot >= 0) return;
        unlist(cell);
        cell.slot = open.size();
        open.add(cell);
    }

    private void unlist(Cell cell) {
        if (cell.slot == BARE) {
            cell.slot = -1;
            bared--;
        }
        if (cell.slot < 0) return;
        Cell last = open.remove(open.size() - 1);
        if (last != cell) {
            open.set(cell.slot, last);
            last.slot = cell.slot;
        }
        cell.slot = -1;
    }

    private void stage(Cell cell, int to) {
        int from = cell.stage;
        if (from == to) return;
        cell.stage = to;
        if (from >= RAW != to >= RAW) for (Cell n : cell.near) if (n != null) n.raws += to >= RAW ? 1 : -1;
        if (from >= DECORATED != to >= DECORATED)
            for (Cell n : cell.near) {
                if (n == null) continue;
                boolean before = n.settled == 9;
                n.settled += to >= DECORATED ? 1 : -1;
                boolean after = n.settled == 9;
                if (before != after) for (Cell m : n.near) if (m != null) m.finals += after ? 1 : -1;
            }
        if (to < LIT) list(cell);
        else unlist(cell);
        if (to == LIT) {
            none = false;
            if (!cell.listed) {
                cell.listed = true;
                lit.add(cell);
            }
        }
    }

    // ---- Priorities. Lock held.

    private int distance(Cell c) {
        int d = focused
                ? Math.min(
                        Math.max(Math.abs(c.x - cx), Math.abs(c.z - cz)),
                        Math.max(Math.abs(c.x - gx), Math.abs(c.z - gz)))
                : Integer.MAX_VALUE;
        if (origin) d = Math.min(d, Math.max(Math.abs(c.x - ox), Math.abs(c.z - oz)) - 2 + Math.max(reach, 2));
        return d;
    }

    private long score(Cell c, int ring) {
        int d = distance(c);
        if (d == Integer.MAX_VALUE || d - ring > Math.max(reach, 2)) return Long.MAX_VALUE;
        int dx = c.x - cx, dz = c.z - cz;
        if (focused && Math.max(Math.abs(dx), Math.abs(dz)) - ring <= Math.max(reach, 2)) return order(dx, dz, ring);
        // Only wanted around another centre, which has no direction from the player.
        return order(Math.max(0, d), 0, ring);
    }

    /**
     * Nearest first, so the finished area grows as a circle. A column that others
     * depend on counts as the nearest of those within {@code ring} columns of it.
     */
    public static long order(int dx, int dz, int ring) {
        long x = Math.max(0, Math.abs(dx) - ring), z = Math.max(0, Math.abs(dz) - ring);
        return x * x + z * z << 32 | Math.min(0xffffffffL, (long) dx * dx + (long) dz * dz);
    }

    private static boolean unheld(Cell c) {
        for (Cell n : c.near) if (n.busy || n.readers != 0 || n.stage == LIVE || n.spills != null) return false;
        return true;
    }

    private static boolean readable(Cell c) {
        for (Cell n : c.near) if (n.busy || n.spills != null && n.stage != LIVE) return false;
        return true;
    }

    /** Blocks may not change while a column is on its way to the region file. */
    private boolean written(int x, int z) {
        return !leaving.containsKey(key(x, z)) && !ChunkSaveBatch.mentions(x, z);
    }

    private boolean written(Cell c) {
        for (Cell n : c.near) if (!written(n.x, n.z)) return false;
        return true;
    }

    private static final int SPILL = 4;

    private int kind;

    /** What this column needs next if nothing else holds it, or 0. */
    private static int job(Cell c) {
        if (c.busy || c.stage >= LIT) return 0;
        if (c.stage == NEW) return RAW;
        if (c.spills != null) return c.readers != 0 ? 0 : SPILL;
        if (c.stage == RAW) return c.raws == 9 ? DECORATED : 0;
        return c.finals == 9 ? LIT : 0;
    }

    private boolean allowed(Cell c, int job) {
        return switch (job) {
            case DECORATED -> unheld(c) && written(c);
            case SPILL -> written(c.x, c.z);
            case LIT -> readable(c);
            default -> true;
        };
    }

    private static int ring(int job) {
        return job == LIT ? 0 : job == DECORATED ? DECORATE_RING : RAW_RING;
    }

    private Cell pick() {
        Cell best = null;
        long least = Long.MAX_VALUE;
        for (int i = 0, n = open.size(); i < n; i++) {
            Cell c = open.get(i);
            int job = job(c);
            if (job == 0) continue;
            long score = score(c, ring(job));
            if (score >= least || !allowed(c, job)) continue;
            best = c;
            least = score;
            kind = job;
        }
        Cell next = barest();
        if (next != null && next.rank < least) {
            best = next;
            kind = RAW;
        }
        return best;
    }

    /** The nearest column that nobody has begun with. */
    private Cell barest() {
        if (!sorted) {
            sorted = true;
            bare.removeIf(c -> c.slot != BARE || c.dropped);
            for (Cell c : bare) c.rank = score(c, RAW_RING);
            bare.sort((a, b) -> Long.compare(b.rank, a.rank));
        }
        for (int i = bare.size() - 1; i >= 0; i--) {
            Cell c = bare.get(i);
            if (c.slot != BARE || c.dropped) {
                if (i == bare.size() - 1) bare.remove(i);
                continue;
            }
            if (c.busy) continue;
            return c.rank == Long.MAX_VALUE ? null : c;
        }
        return null;
    }

    /** Something that the column the game waits for depends on. */
    private Cell pressing() {
        Cell u = urgent;
        if (u == null) return null;
        for (int r = 0; r <= RAW_RING; r++)
            for (int dz = -r; dz <= r; dz++)
                for (int dx = -r; dx <= r; dx += Math.abs(dz) == r || r == 0 ? 1 : 2 * r) {
                    Cell c = cells.get(key(u.x + dx, u.z + dz));
                    if (c == null) continue;
                    int job = job(c);
                    if (job == 0 || r > ring(job) || !allowed(c, job)) continue;
                    kind = job;
                    return c;
                }
        return null;
    }

    // ---- Workers.

    @Override
    public boolean work(Worker worker, int band) {
        Cell cell;
        int job;
        Chunk save = null;
        lock.lock();
        try {
            if (paused || closed) return false;
            if (band == WorkerPool.IDLE || band == WorkerPool.NORMAL && outbox.size() > 512) {
                // BTA writes from one thread, and everybody else would only wait for its lock.
                if (saving || (save = outbox.poll()) == null) {
                    if (band == WorkerPool.IDLE) return false;
                }
            }
            if (save != null) {
                saving = true;
                active++;
                cell = null;
                job = 0;
            } else {
                if (band == WorkerPool.URGENT && urgent == null) return false;
                cell = band == WorkerPool.URGENT ? pressing() : pick();
                if (cell == null) return false;
                job = kind;
                active++;
                if (job == DECORATED) for (Cell n : cell.near) n.busy = true;
                else cell.busy = true;
                if (job == LIT) for (Cell n : cell.near) n.readers++;
            }
        } finally {
            lock.unlock();
        }
        long start = System.nanoTime();
        try {
            if (save != null) save(save);
            else
                switch (job) {
                    case RAW -> raw(worker, cell);
                    case DECORATED -> decorate(worker, cell);
                    case LIT -> light(worker, cell);
                    default -> absorb(worker, cell);
                }
        } catch (Throwable error) {
            fail(error);
        } finally {
            nanos[job].add(System.nanoTime() - start);
            jobs[job].increment();
            boolean waiting;
            lock.lock();
            try {
                active--;
                if (save != null) saving = false;
                waiting = urgent != null || paused || closed;
                if (waiting) changed.signalAll();
                if (abandoned && active == 0) forget();
            } finally {
                lock.unlock();
            }
            // The next step towards an urgent column may just have become possible.
            if (urgent != null) WorkerPool.alarm();
            else WorkerPool.wake();
        }
        return true;
    }

    private void fail(Throwable error) {
        System.getLogger("BTA Optimisations").log(System.Logger.Level.ERROR, "Column pipeline failed", error);
        lock.lock();
        try {
            if (failure == null) failure = error;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    private Chunk load(int x, int z) {
        try {
            // An unloaded column may still be on its way to the region file.
            while (true) {
                Chunk pending;
                lock.lock();
                try {
                    pending = leaving.get(key(x, z));
                    if (pending != null) outbox.remove(pending);
                } finally {
                    lock.unlock();
                }
                if (pending == null) break;
                save(pending);
            }
            while (ChunkSaveBatch.pending(world, x, z)) LockSupport.parkNanos(200_000);
            Chunk saved = storage.loadChunk(world, x, z);
            if (saved != null) {
                ChunkMemoryPool.settleLoaded(saved);
                return saved;
            }
        } catch (IOException broken) {
            System.getLogger("BTA Optimisations")
                    .log(System.Logger.Level.ERROR, "Error loading chunk at " + x + ", " + z, broken);
        }
        return null;
    }

    private void raw(Worker worker, Cell cell) {
        WorkerWorld site = worker.site(this);
        reuse();
        Chunk chunk = load(cell.x, cell.z);
        if (chunk == null) {
            chunk = site.generate(cell.x, cell.z);
            // Identical terrain can be generated again at any time.
            chunk.isModified = false;
        }
        UnlitLava.find(chunk, ColumnLightSolver.lamps(chunk));
        lock.lock();
        try {
            cell.chunk = chunk;
            cell.busy = false;
            stage(cell, chunk.isTerrainPopulated ? DECORATED : RAW);
        } finally {
            lock.unlock();
        }
    }

    /** Columns that have left, first the one that did so first. Lock held. */
    private final ArrayDeque<ChunkMemoryPool.Left> left = new ArrayDeque<>();
    /** Columns waiting for their save to finish before arrays can return to {@link ChunkMemoryPool}. Lock held. */
    private final ArrayDeque<ChunkMemoryPool.Left> savingLeft = new ArrayDeque<>();

    /** Takes back the arrays and shells of ripe columns, more aggressively when Stock runs low. */
    private void reuse() {
        ChunkMemoryPool.Left[] ripe = null;
        int want = ChunkMemoryPool.low() ? 12 : 4;
        long quiet = ChunkMemoryPool.quiet();
        ChunkMemoryPool.reuse(quiet);
        lock.lock();
        try {
            int n = 0;
            // Drain columns whose saves have finished first.
            for (int i = 0, lim = Math.min(savingLeft.size(), 32); i < lim && n < want; i++) {
                var first = savingLeft.poll();
                if (!first.ripe(quiet) || !written(first.x, first.z)) {
                    savingLeft.add(first);
                    continue;
                }
                if (ripe == null) ripe = new ChunkMemoryPool.Left[want];
                ripe[n++] = first;
            }
            for (int i = 0; i < 32 && n < want; i++) {
                var first = left.peek();
                if (first == null || !first.ripe(quiet)) break;
                left.poll();
                // The save thread reads the arrays themselves.
                if (!written(first.x, first.z)) {
                    savingLeft.add(new ChunkMemoryPool.Left(first));
                    continue;
                }
                if (ripe == null) ripe = new ChunkMemoryPool.Left[want];
                ripe[n++] = first;
            }
        } finally {
            lock.unlock();
        }
        if (ripe != null) for (var column : ripe) if (column != null) column.collect();
    }

    private static void own(Chunk chunk, World world, boolean loaded) {
        ((ChunkHooks) (Object) chunk).btaopt$world(world);
        chunk.isLoaded = loaded;
        if (!chunk.tileEntityMap.isEmpty()) for (TileEntity tile : chunk.tileEntityMap.values()) tile.worldObj = world;
        // Features may drop items. Those belong to the world their column ends up in.
        if (!(world instanceof WorkerWorld))
            for (int i = 0; i < 16; i++) {
                var entities = chunk.getSection(i).entities;
                if (!entities.isEmpty()) for (var entity : entities) entity.setWorld(world);
            }
    }

    private void decorate(Worker worker, Cell cell) {
        WorkerWorld site = worker.site(this);
        var held = new Chunk[9];
        for (int i = 0; i < 9; i++) {
            held[i] = cell.near[i].chunk;
            own(held[i], site, true);
        }
        List<DistantWrites> beyond;
        int[] ticks;
        site.site.enter(cell.x, cell.z, held);
        try {
            site.decorate(cell.chunk, held);
        } finally {
            beyond = site.site.leave();
            ticks = site.drainTicks();
            for (Chunk c : held) c.isLoaded = false;
        }
        lock.lock();
        try {
            for (Cell n : cell.near) {
                n.busy = false;
                n.lamps = null;
            }
            stage(cell, DECORATED);
            if (ticks != null)
                for (int i = 0; i < ticks.length; i += 4) {
                    Cell at = cells.get(key(ticks[i] >> 4, ticks[i + 2] >> 4));
                    if (at == null) continue;
                    if (at.ticks == null) at.ticks = new IntArrayList(8);
                    at.ticks.add(ticks[i]);
                    at.ticks.add(ticks[i + 1]);
                    at.ticks.add(ticks[i + 2]);
                    at.ticks.add(ticks[i + 3]);
                }
            for (DistantWrites spill : beyond) deliver(spill);
        } finally {
            lock.unlock();
        }
    }

    /** Lock held. */
    private void deliver(DistantWrites spill) {
        Cell at = cells.get(key(spill.x(), spill.z()));
        if (at == null) {
            orphans.computeIfAbsent(key(spill.x(), spill.z()), k -> new ArrayList<>())
                    .add(spill);
            return;
        }
        if (at.stage == LIVE) {
            liveSpills.add(spill);
            return;
        }
        if (at.spills == null) at.spills = new ArrayList<>();
        at.spills.add(spill);
        for (Cell n : at.near) if (n != null && n.stage == LIT) stage(n, DECORATED);
    }

    private void absorb(Worker worker, Cell cell) {
        List<DistantWrites> spills;
        lock.lock();
        try {
            spills = cell.spills;
            cell.spills = null;
        } finally {
            lock.unlock();
        }
        if (spills != null) {
            own(cell.chunk, worker.site(this), false);
            for (DistantWrites spill : spills) spill.apply(cell.chunk);
        }
        lock.lock();
        try {
            cell.busy = false;
            cell.lamps = null;
            // A light pass may have finished while the write was pending.
            for (Cell n : cell.near) if (n != null && n.stage == LIT) stage(n, DECORATED);
        } finally {
            lock.unlock();
        }
    }

    private void light(Worker worker, Cell cell) {
        var near = new Chunk[9];
        var lamps = new int[9][];
        var seen = cell.seen;
        for (int i = 0; i < 9; i++) {
            Cell n = cell.near[i];
            near[i] = n.chunk;
            seen[i] = ((ChunkHooks) (Object) near[i]).btaopt$edits();
            int[] known = n.lamps;
            if (known == null || n.lampEdits != seen[i]) {
                known = ColumnLightSolver.lamps(near[i]);
                n.lampEdits = seen[i];
                n.lamps = known;
            }
            lamps[i] = known;
        }
        byte[][] pages = worker.flood.solve(near, lamps, !world.getWorldType().hasCeiling(), sun);
        cell.dark = worker.flood.dark;
        Chunk chunk = cell.chunk;
        boolean quiet = true, differs = false, seedBands = chunk.getClass() == Chunk.class && !Blocks.shouldTick[0];
        long bands = 0;
        var old = new byte[16][];
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            byte[] page = pages[i];
            if (!differs)
                differs = page == null
                        ? section.lightData != null && !dark(section.lightData)
                        : !Arrays.equals(page, section.lightData);
            if (section.lightData != null
                    && section.lightData.length == 4096
                    && !SharedLightPages.shared(section.lightData)) old[i] = section.lightData;
            section.lightData = page;
            if (quiet && section.blocks != null)
                for (short id : section.blocks)
                    if (BlockTraits.REACTS[id & 0x3fff]) {
                        quiet = false;
                        break;
                    }
            if (seedBands) {
                if (section.getClass() != ChunkSection.class || section.yPosition != i || section.chunk != chunk)
                    seedBands = false;
                else bands |= (long) RandomTickBands.flags(section.blocks, Blocks.shouldTick) << (i << 2);
            }
        }
        if (differs) chunk.isModified = true;
        if (UnlitLava.of(chunk) != null) UnlitLava.find(chunk, lamps[4]);
        var state = (ChunkHooks) (Object) chunk;
        state.btaopt$quiet(quiet);
        if (seedBands) ((RandomTickBands) (Object) chunk).btaopt$seed(bands);
        own(chunk, world, false);
        for (TileEntity tile : chunk.tileEntityMap.values()) tile.validate();
        lock.lock();
        try {
            cell.busy = false;
            if (ChunkMemoryPool.on()) left.add(new ChunkMemoryPool.Left(cell.x, cell.z, null, old));
            boolean clean = true;
            for (Cell n : cell.near) {
                n.readers--;
                if (n.spills != null && n.stage != LIVE) clean = false;
            }
            if (clean) stage(cell, LIT);
        } finally {
            lock.unlock();
        }
    }

    private static boolean dark(byte[] page) {
        for (byte b : page) if (b != 0) return false;
        return true;
    }

    private void save(Chunk chunk) {
        try {
            storage.saveChunk(world, chunk);
        } catch (IOException broken) {
            System.getLogger("BTA Optimisations")
                    .log(
                            System.Logger.Level.ERROR,
                            "Error saving chunk at " + chunk.pos.x + ", " + chunk.pos.z,
                            broken);
        }
        lock.lock();
        try {
            leaving.remove(key(chunk.pos.x, chunk.pos.z), chunk);
        } finally {
            lock.unlock();
        }
    }

    private final Map<Int2IntArrayMap, short[]> variants = new IdentityHashMap<>();
    /**
     * What an ore becomes in each stone, or -1. The map is a list that BTA goes through for every
     * block of a vein, and that was half of the time for a decoration.
     */
    short[] variants(Int2IntArrayMap map) {
        synchronized (variants) {
            return variants.computeIfAbsent(map, m -> {
                var table = new short[0x4000];
                for (int id = 0; id < table.length; id++) table[id] = (short) (m.containsKey(id) ? m.get(id) : -1);
                return table;
            });
        }
    }

    /** Terrain for a private copy. Called on a worker in the middle of a decoration. */
    Chunk peek(WorkerWorld site, int x, int z) {
        lock.lock();
        try {
            Cell cell = cells.get(key(x, z));
            if (cell != null && cell.stage >= RAW) return cell.chunk;
        } finally {
            lock.unlock();
        }
        Chunk chunk = load(x, z);
        return chunk != null ? chunk : site.generator.generate(x, z);
    }

    // ---- Game thread.

    private void check() {
        if (failure != null) throw new IllegalStateException("Chunk generation failed", failure);
    }

    /** Follow the player and the renderer grid. {@code reach} is the radius of the squares that stay loaded. */
    public void focus(boolean player, int x, int z, int gx, int gz, int reach, boolean origin, int ox, int oz) {
        check();
        // Only the game thread writes these, and it calls this in every frame.
        boolean moved = player != focused
                || x != cx
                || z != cz
                || gx != this.gx
                || gz != this.gz
                || reach != this.reach
                || origin != this.origin
                || ox != this.ox
                || oz != this.oz;
        boolean due = !pruneBuf.isEmpty() || stale && (moved || System.nanoTime() - lastPrune >= 50_000_000L);
        if (!moved && !due && joined) return;
        if (!joined) lock.lock();
        // The next frame tries again.
        else if (!soon()) return;
        try {
            int before = cells.size();
            focused = player;
            cx = x;
            cz = z;
            this.gx = gx;
            this.gz = gz;
            this.reach = reach;
            this.origin = origin;
            this.ox = ox;
            this.oz = oz;
            if (moved) {
                ChunkMemoryPool.expect(reach - 1);
                if (player) {
                    square(x, z, reach + RAW_RING);
                    if (gx != x || gz != z) square(gx, gz, reach + RAW_RING);
                }
                if (origin) square(ox, oz, 2 + RAW_RING);
                stale = true;
                sorted = none = false;
            }
            // After a big jump (many new cells ensured), defer pruning to the next frame so the two do not stack.
            if (due && (!moved || cells.size() - before <= 256)) prune();
        } finally {
            lock.unlock();
        }
        if (!joined) {
            // Not from the constructor, because the world is still being built then.
            joined = true;
            caves = new CaveCarver(world);
            WorkerPool.join(this);
        } else if (moved) WorkerPool.wake();
    }

    private boolean stale, joined;
    private long lastPrune;
    private final ArrayList<Cell> pruneBuf = new ArrayList<>();

    /**
     * Takes the lock unless that takes longer than a frame can spare. A worker holds it for a few
     * microseconds, but for much longer if its core is taken away from it in the meantime.
     */
    private boolean soon() {
        try {
            return lock.tryLock(300, TimeUnit.MICROSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return lock.tryLock();
        }
    }

    private void square(int x, int z, int radius) {
        for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) ensure(x + dx, z + dz);
    }

    private void prune() {
        int limit = Math.max(reach, 2) + RAW_RING + KEEP;
        if (pruneBuf.isEmpty()) {
            lastPrune = System.nanoTime();
            stale = false;
            for (Cell cell : cells.values()) {
                if (distance(cell) <= limit) continue;
                if (cell.busy || cell.readers != 0 || cell.stage == LIVE || cell == urgent) {
                    stale = true;
                    continue;
                }
                pruneBuf.add(cell);
            }
            if (pruneBuf.isEmpty()) return;
        }
        long deadline = System.nanoTime() + 300_000L;
        boolean unlit = false;
        for (int done = 0; done < 128 && !pruneBuf.isEmpty(); done++) {
            Cell cell = pruneBuf.remove(pruneBuf.size() - 1);
            if (cell.dropped || distance(cell) <= limit) continue;
            if (cell.busy || cell.readers != 0 || cell.stage == LIVE || cell == urgent) {
                stale = true;
                continue;
            }
            if (cell.listed) unlit = true;
            Chunk chunk = cell.chunk;
            int stage = cell.stage;
            remove(cell);
            if (stage >= RAW && chunk.isModified && !chunk.neverSave) {
                own(chunk, world, false);
                post(chunk);
            }
            if (stage >= RAW && ChunkMemoryPool.on()) left.add(new ChunkMemoryPool.Left(cell.x, cell.z, chunk, null));
            if ((done & 15) == 15 && System.nanoTime() >= deadline) break;
        }
        if (unlit)
            lit.removeIf(c -> {
                if (c.stage == LIT) return false;
                c.listed = false;
                return true;
            });
    }

    /** Lock held. */
    private void post(Chunk chunk) {
        chunk.isModified = false;
        leaving.put(key(chunk.pos.x, chunk.pos.z), chunk);
        outbox.add(chunk);
    }

    /** Queue a live or just unloaded column for the save thread without waiting for it. */
    public void store(Chunk chunk) {
        lock.lock();
        try {
            if (!leaving.containsKey(key(chunk.pos.x, chunk.pos.z))) post(chunk);
        } finally {
            lock.unlock();
        }
        WorkerPool.wake();
    }

    /** Use this terrain, which somebody already built on, for its column. */
    public void adopt(Chunk chunk) {
        lock.lock();
        try {
            Cell cell = ensure(chunk.pos.x, chunk.pos.z);
            if (cell.stage != NEW || cell.busy) return;
            cell.chunk = chunk;
            chunk.isModified = true;
            stage(cell, RAW);
        } finally {
            lock.unlock();
        }
    }

    /** The nearest finished column, now owned by the game thread. */
    public Cell next() {
        if (none) {
            check();
            return null;
        }
        if (!soon()) return null;
        try {
            check();
            Cell best = null;
            int at = -1;
            long least = Long.MAX_VALUE;
            for (int i = lit.size() - 1; i >= 0; i--) {
                Cell c = lit.get(i);
                if (c.stage != LIT) {
                    c.listed = false;
                    Cell last = lit.remove(lit.size() - 1);
                    if (i < lit.size()) lit.set(i, last);
                    if (at == lit.size()) at = i;
                    continue;
                }
                long score = score(c, 0);
                if (score < least) {
                    least = score;
                    best = c;
                    at = i;
                }
            }
            if (best == null) {
                none = true;
                return null;
            }
            best.listed = false;
            Cell last = lit.remove(lit.size() - 1);
            if (at < lit.size()) lit.set(at, last);
            stage(best, LIVE);
            return best;
        } finally {
            lock.unlock();
        }
    }
    /** Nothing in {@link #lit} is wanted. Until that changes the game thread need not ask for the lock. */
    private volatile boolean none;

    private Cell claim(Cell cell) {
        cell.listed = false;
        lit.remove(cell);
        stage(cell, LIVE);
        return cell;
    }

    /** Lock held. */
    private Cell need(int x, int z) {
        for (int dz = -RAW_RING; dz <= RAW_RING; dz++)
            for (int dx = -RAW_RING; dx <= RAW_RING; dx++) ensure(x + dx, z + dz);
        Cell cell = ensure(x, z);
        urgent = cell;
        WorkerPool.alarm();
        return cell;
    }

    /** Has every worker help with this column, but does not wait for it. */
    public void ask(int x, int z) {
        if (!soon()) return;
        try {
            asked = true;
            Cell cell = cells.get(key(x, z));
            if (cell != null && cell.stage >= LIT) urgent = null;
            else if (cell == null || cell != urgent) need(x, z);
        } finally {
            lock.unlock();
        }
    }

    private boolean asked;

    /** Nobody waits for what {@link #ask} asked for any more. */
    public void calm() {
        if (!asked || !soon()) return;
        asked = false;
        urgent = null;
        lock.unlock();
    }

    /**
     * Return this column once it is finished. Every worker helps. A tick lets
     * the game draw frames meanwhile, and anybody else waits right here.
     */
    public Cell demand(int x, int z) {
        long start = System.nanoTime();
        lock.lock();
        try {
            Cell cell = need(x, z);
            while (cell.stage < LIT) {
                check();
                if (closed) throw new IllegalStateException("Column requested after close");
                if (TickSlicer.patient()) {
                    lock.unlock();
                    try {
                        TickSlicer.starve();
                    } finally {
                        lock.lock();
                    }
                    // The game thread may have asked for another one, or moved the focus.
                    if (urgent != cell || cell.dropped) cell = need(x, z);
                    continue;
                }
                try {
                    changed.await(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    /* the caller needs this column */
                }
            }
            urgent = null;
            demands++;
            stale = true;
            return cell.stage == LIVE ? cell : claim(cell);
        } finally {
            urgent = null;
            demandNanos += System.nanoTime() - start;
            lock.unlock();
        }
    }

    private final TilePos tickPos = new TilePos();

    /** Hand over ticks from decoration once BTA's own loaded-area test can pass. */
    public void scheduleTicks(Cell arrived) {
        for (Cell cell : arrived.near) {
            if (cell == null || cell.ticks == null || cell.stage != LIVE) continue;
            boolean ready = true;
            for (Cell n : cell.near)
                if (n == null || n.stage != LIVE) {
                    ready = false;
                    break;
                }
            if (!ready) continue;
            var ticks = cell.ticks;
            cell.ticks = null;
            int[] raw = ticks.elements();
            for (int i = 0, n = ticks.size(); i < n; i += 4) {
                tickPos.set(raw[i], raw[i + 1], raw[i + 2]);
                int meta = raw[i + 3];
                var block = Blocks.blocksList[meta & 0x3fff];
                if (block != null) world.scheduleBlockUpdate(tickPos, block, meta >>> 14);
            }
        }
    }

    /** Why a column is not live yet. */
    public String describe(int x, int z) {
        Cell c = cells.get(key(x, z));
        return c == null
                ? "none"
                : "stage" + c.stage + (c.busy ? " busy" : "") + " raws" + c.raws + " settled" + c.settled + " finals"
                        + c.finals + " readers" + c.readers + " slot" + c.slot + (c.listed ? " listed" : "")
                        + (c.spills != null ? " spills" : "") + " d" + distance(c);
    }

    public String summary() {
        lock.lock();
        try {
            return "Preparing: " + (open.size() + bared) + ", Ready: " + lit.size() + ", Saving: " + outbox.size();
        } finally {
            lock.unlock();
        }
    }

    /** Up to which height the sides of a new column need {@link dev.kxnar.bta.lighting.LiveLightingEngine#meet}, or -1. */
    public static int dark(Cell cell) {
        return cell.dark;
    }

    /** Whether live neighbours changed after this column's light was solved. */
    public int staleSides(Cell cell) {
        int mask = 0;
        for (int i = 0; i < 9; i++) {
            Cell n = cell.near[i];
            if (i != 4
                    && n != null
                    && n.stage == LIVE
                    && n.chunk != null
                    && ((ChunkHooks) (Object) n.chunk).btaopt$edits() != cell.seen[i]) mask |= 1 << i;
        }
        return mask;
    }

    /**
     * The game thread has unlinked this column. Keep it in memory for a while, but
     * out of the workers' reach until BTA's own lists have let go of its contents.
     */
    public void retire(int x, int z) {
        lock.lock();
        try {
            Cell cell = cells.get(key(x, z));
            if (cell == null || cell.stage != LIVE) return;
            // Queued light updates are dropped with the column. Solve it again if it returns.
            cell.lamps = null;
            if (UnlitLava.of(cell.chunk) != null) UnlitLava.find(cell.chunk, ColumnLightSolver.lamps(cell.chunk));
            cell.busy = true;
            retired.add(cell);
            stage(cell, DECORATED);
            stale = true;
        } finally {
            lock.unlock();
        }
    }

    private final ArrayList<Cell> retired = new ArrayList<>();

    /** Nothing on the game thread refers to retired columns any more. */
    public void release() {
        if (retired.isEmpty()) return;
        lock.lock();
        try {
            for (Cell cell : retired) cell.busy = false;
            retired.clear();
        } finally {
            lock.unlock();
        }
        WorkerPool.wake();
    }

    /** All columns around this one are live. Also true at the edge of the square. */
    public boolean surrounded(int x, int z) {
        Cell cell = cells.get(key(x, z));
        if (cell == null) return false;
        for (Cell n : cell.near) if (n == null || n.stage != LIVE) return false;
        return true;
    }

    public Cell cell(int x, int z) {
        return cells.get(key(x, z));
    }

    public DistantWrites nextLiveSpill() {
        lock.lock();
        try {
            return liveSpills.poll();
        } finally {
            lock.unlock();
        }
    }

    /** Place structure writes that arrived for live columns within the time deadline. */
    public void settleSpills(long deadline) {
        while (!liveSpills.isEmpty()) {
            DistantWrites spill = nextLiveSpill();
            if (spill == null) return;
            Cell cell;
            lock.lock();
            try {
                cell = cells.get(key(spill.x(), spill.z()));
                if (cell == null || cell.stage != LIVE) {
                    deliver(spill);
                    continue;
                }
            } finally {
                lock.unlock();
            }
            spill.place(world, cell.chunk);
            if (deadline != 0 && System.nanoTime() >= deadline) return;
        }
    }

    public void settleSpills() {
        settleSpills(0);
    }

    /**
     * Write every column that only exists here. Used before BTA's own full save,
     * so a save taken at any time contains whole trees and structures.
     */
    public void flush(ChunkGenerator generator) {
        var pending = new ArrayList<Chunk>();
        var homeless = new ArrayList<DistantWrites>();
        lock.lock();
        try {
            paused = true;
            while (active != 0) changed.awaitUninterruptibly();
            pending.addAll(outbox);
            outbox.clear();
            var unlit = new ArrayList<Cell>();
            for (Cell cell : cells.values()) {
                Chunk chunk = cell.chunk;
                if (cell.stage == LIVE || cell.stage < RAW || chunk.neverSave) continue;
                own(chunk, world, false);
                if (cell.spills != null) {
                    for (DistantWrites spill : cell.spills) spill.apply(chunk);
                    cell.spills = null;
                    cell.lamps = null;
                }
                if (!chunk.isModified) continue;
                chunk.isModified = false;
                pending.add(chunk);
                if (cell.stage < LIT) unlit.add(cell);
            }
            provisional(unlit);
            for (var list : orphans.values()) homeless.addAll(list);
            orphans.clear();
            for (Cell cell : cells.values())
                if (cell.spills != null && cell.stage < RAW) {
                    homeless.addAll(cell.spills);
                    cell.spills = null;
                }
        } finally {
            lock.unlock();
        }
        try {
            // Before anything enters BTA's queue. The caller may hold the lock
            // that the writer needs, and then a queued column cannot be read back.
            var targets = new HashMap<Long, Chunk>();
            for (Chunk chunk : pending) targets.put(key(chunk.pos.x, chunk.pos.z), chunk);
            for (DistantWrites spill : homeless) {
                Chunk target = targets.computeIfAbsent(key(spill.x(), spill.z()), k -> {
                    Chunk c = load(spill.x(), spill.z());
                    if (c == null) c = generator.generate(spill.x(), spill.z());
                    pending.add(c);
                    return c;
                });
                spill.apply(target);
            }
            for (Chunk chunk : pending) {
                chunk.isModified = false;
                save(chunk);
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

    /**
     * Light for columns that are saved before their surroundings are finished.
     * This mod solves them again when they load. Without it BTA uses what is stored.
     */
    private void provisional(List<Cell> cells) {
        var solver = ThreadLocal.withInitial(ColumnLightSolver::new);
        cells.parallelStream().forEach(cell -> {
            var near = new Chunk[9];
            var lamps = new int[9][];
            for (int i = 0; i < 9; i++) {
                Cell n = cell.near[i];
                // A column that does not exist yet most likely resembles this one.
                boolean there = n != null && n.stage >= RAW;
                near[i] = there ? n.chunk : cell.chunk;
                // Its light would wake lava that is dark in the original.
                lamps[i] = there ? ColumnLightSolver.lamps(near[i]) : new int[0];
            }
            byte[][] pages =
                    solver.get().solve(near, lamps, !world.getWorldType().hasCeiling(), sun);
            for (int i = 0; i < 16; i++) cell.chunk.getSection(i).lightData = pages[i];
        });
    }

    /** Stop taking work and wait for running jobs. Columns stay available for {@link #flush}. */
    public void close() {
        WorkerPool.leave(this);
        lock.lock();
        try {
            if (closed) return;
            closed = true;
            while (active != 0) changed.awaitUninterruptibly();
        } finally {
            lock.unlock();
        }
        System.out.println(stats() + " open=" + (open.size() + bared) + " lit=" + lit.size() + " focus=" + cx + "," + cz
                + "," + gx + "," + gz + " reach=" + reach + " outbox=" + outbox.size());
    }

    /** Drop every column. BTA does this when it leaves a world, before it closes it. */
    public void forget() {
        lock.lock();
        try {
            boolean before = paused;
            paused = true;
            while (active != 0) changed.awaitUninterruptibly();
            ChunkMemoryPool.leave(cells.values());
            if (caves != null) {
                caves.release();
                caves = null;
            }
            cells.clear();
            open.clear();
            bare.clear();
            bared = 0;
            lit.clear();
            left.clear();
            savingLeft.clear();
            pruneBuf.clear();
            // The next focus starts over.
            reach = -1;
            paused = before;
        } finally {
            lock.unlock();
        }
    }

    public String stats() {
        var line = new StringBuilder("PIPELINE workers=" + WorkerPool.SIZE);
        String[] names = {"save", "raw", "decorate", "light", "spill"};
        for (int i = 0; i < 5; i++) {
            long n = jobs[i].sum();
            line.append(' ').append(names[i]).append('=').append(n);
            if (n != 0) line.append('@').append(nanos[i].sum() / n / 1000).append("us");
        }
        return line.append(" demands=")
                .append(demands)
                .append(" waited=")
                .append(demandNanos / 1000000)
                .append("ms")
                .toString();
    }
}
