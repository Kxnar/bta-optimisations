package dev.kxnar.bta.mesh;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.threads.Worker;
import dev.kxnar.bta.threads.WorkerPool;
import dev.kxnar.bta.world.ChunkStreamer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.TilePosc;

/**
 * Rebuilds dirty sections on the {@link WorkerPool}, one column at a time and nearest
 * first. The game thread only decides what is dirty and copies finished packets.
 *
 * Edits to sections that are already on screen near the player are built before
 * the frame that follows them is drawn, as BTA does, but on every core at once.
 */
public final class MeshScheduler implements WorkerPool.Source {
    /** Implemented by ChunkRendererMultiDraw. */
    public interface Slot {
        void btaopt$show(SectionMesh mesh, ChunkStreamer provider);

        void btaopt$reveal(boolean visible);

        TilePosc btaopt$position();
    }

    private static final long FRAME_NS = Long.getLong("btaopt.meshMicros", 1500) * 1000;
    private static final long EDIT_NS = Long.getLong("btaopt.editMicros", 4000) * 1000;
    /** BTA rebuilds sections up to this far away without waiting for a later frame. */
    private static final double NEAR = 2048;

    private static final boolean TRACE = Boolean.getBoolean("btaopt.trace");
    private long traced;
    private static MeshScheduler running;

    private static final class Column {
        int x, z;
        /** Sections that wait for a build, that are out of date, and that show something. */
        int dirty, stale, shown;

        Job job;
        boolean waiting, ripe, edited;
        /** Whether only the lowest section has moved here so far. */
        boolean lags = RendererChoice.DIRECT;
        /** Its place in the list of waiting columns. */
        int at;
    }

    private static final class Job {
        final Column column;
        final Chunk[] near;
        final int x, z;
        final SectionMesh[] built = new SectionMesh[16];
        // Guarded by lock until a thread takes the job.
        int mask;
        int heapAt = -1;
        boolean taken, rush;
        volatile boolean cancelled;
        double score;

        Job(Column column, Chunk[] near) {
            this.column = column;
            this.near = near;
            x = column.x;
            z = column.z;
        }
    }

    private final Object lock = new Object();
    // Min-heap by score, nearest at index 0.
    private Job[] heap = new Job[256];
    private int heapSize;
    private final ArrayDeque<Job> rush = new ArrayDeque<>();

    private void siftUp(int i, Job job) {
        double s = job.score;
        while (i > 0) {
            int p = (i - 1) >>> 1;
            Job parent = heap[p];
            if (parent.score <= s) break;
            heap[i] = parent;
            parent.heapAt = i;
            i = p;
        }
        heap[i] = job;
        job.heapAt = i;
    }

    private void siftDown(int i, Job job) {
        double s = job.score;
        int half = heapSize >>> 1;
        while (i < half) {
            int c = (i << 1) + 1;
            Job child = heap[c];
            int right = c + 1;
            if (right < heapSize && heap[right].score < child.score) child = heap[c = right];
            if (s <= child.score) break;
            heap[i] = child;
            child.heapAt = i;
            i = c;
        }
        heap[i] = job;
        job.heapAt = i;
    }

    private void heapPush(Job job) {
        if (heapSize == heap.length) heap = Arrays.copyOf(heap, heap.length * 2);
        siftUp(heapSize++, job);
    }

    private Job heapPop() {
        Job top = heap[0];
        top.heapAt = -1;
        Job last = heap[--heapSize];
        heap[heapSize] = null;
        if (heapSize > 0) siftDown(0, last);
        return top;
    }

    private boolean heapRemove(Job job) {
        int i = job.heapAt;
        if (i < 0) return false;
        job.heapAt = -1;
        Job last = heap[--heapSize];
        heap[heapSize] = null;
        if (i < heapSize) {
            if (last.score < job.score) siftUp(i, last);
            else siftDown(i, last);
        }
        return true;
    }

    private void heapify() {
        for (int i = (heapSize >>> 1) - 1; i >= 0; i--) siftDown(i, heap[i]);
    }

    private final ConcurrentLinkedQueue<Job> done = new ConcurrentLinkedQueue<>();
    private int active;
    private volatile Thread sleeper;

    private World world;
    private ChunkRenderer[] slots;
    private Column[] columns = new Column[0];
    private int xs, ys, zs;
    private boolean moved, joined;
    private final ArrayList<Column> waiting = new ArrayList<>();
    /** Those of them for which something changed since they were last looked at. */
    private final ArrayList<Column> ripe = new ArrayList<>();

    private final ArrayList<Column> edited = new ArrayList<>();
    /** Light belongs to an edit if it changes at most this long after it. */
    private static final long WAKE_NS = 250_000_000;

    private long handled = System.nanoTime() - WAKE_NS;
    /** The game thread works off changes of light, whoever made them. */
    public static boolean spreading;

    private int pending, inFlight;
    private final Thread owner = Thread.currentThread();
    private double eyeX, eyeY, eyeZ, sortedX, sortedZ;
    private float lookX, lookZ;
    private long arrivals = -1;
    private boolean changed;
    private final ChunkPos probe = new ChunkPos();
    private static long jobs, sections, busyNs, commitNs, commits, rushes, rushNs, retries;

    public MeshScheduler() {
        running = this;
    }

    // ---- Dirty tracking. Game thread.

    /** BTA replaced its renderer grid. */
    public void adopt(World world, ChunkRenderer[] slots, int xs, int ys, int zs) {
        cancel();
        AtlasTransparency.refresh();
        this.world = world;
        this.slots = slots;
        this.xs = xs;
        this.ys = ys;
        this.zs = zs;
        waiting.clear();
        ripe.clear();
        edited.clear();
        pending = 0;
        columns = new Column[xs * zs];
        late = 0;
        for (int z = 0; z < zs; z++)
            for (int x = 0; x < xs; x++) {
                var column = columns[z * xs + x] = new Column();
                place(column, x, z);
            }
        moved = false;
        for (var slot : slots) ((Slot) slot).btaopt$reveal(false);
        drawn = new int[slots.length];
        marks = new int[slots.length];
        drawnCount = 0;
        VisibleSections.MAIN.resize(xs, ys, zs);
        centre();
    }

    private static volatile ChunkPos centre;
    /** The column in the middle of the renderer grid, which trails the player by up to one column. */
    public static ChunkPos middle() {
        return centre;
    }

    private void centre() {
        int x = Integer.MAX_VALUE, z = Integer.MAX_VALUE;
        for (Column c : columns) {
            x = Math.min(x, c.x);
            z = Math.min(z, c.z);
        }
        centre = new ChunkPos(x + xs / 2, z + zs / 2);
        VisibleSections.MAIN.place(x, z);
    }

    private TilePosc corner(int x, int z) {
        return ((Slot) slots[z * ys * xs + x]).btaopt$position();
    }

    private void place(Column column, int x, int z) {
        var at = corner(x, z);
        column.x = at.x() >> 4;
        column.z = at.z() >> 4;
        column.shown = 0;
        mark(column, (1 << ys) - 1);
    }

    /** BTA moved part of its grid to follow the camera. */
    public void moved() {
        moved = true;
    }

    private void follow() {
        moved = false;
        VisibleSections.MAIN.settle();
        for (int z = 0; z < zs; z++)
            for (int x = 0; x < xs; x++) {
                var column = columns[z * xs + x];
                var at = corner(x, z);
                if (column.x == at.x() >> 4 && column.z == at.z() >> 4) continue;
                drop(column);
                VisibleSections.MAIN.clearColumn((z * ys) * xs + x, ys, xs);
                place(column, x, z);
            }
        centre();
    }

    /** All but the lowest section of this column of the grid stay where they were for now. */
    public void lag(int column) {
        // BTA also sorts a new grid, before this knows it. All columns of that one count as late.
        if (column < columns.length) columns[column].lags = true;
        late = 0;
    }
    /** Up to where every column of the grid has all its sections in place. */
    private int late;

    /** Moving all of them at once takes 20 ms at render distance 24. */
    private void catchUp() {
        for (int left = 48; late < columns.length && left > 0; late++)
            if (columns[late].lags) {
                raise(columns[late], late % xs, late / xs);
                left--;
            }
    }

    private void raise(Column column, int x, int z) {
        column.lags = false;
        for (int y = 1; y < ys; y++) {
            var slot = slots[(z * ys + y) * xs + x];
            slot.reset();
            slot.setPos(column.x << 4, y << 4, column.z << 4);
            slot.setDirty(true);
        }
    }

    private void drop(Column column) {
        Job job = column.job;
        if (job == null) return;
        column.job = null;
        job.cancelled = true;
        inFlight--;
        synchronized (lock) {
            if (!job.taken) {
                if (job.rush) rush.remove(job);
                else heapRemove(job);
            }
        }
    }

    private void mark(Column column, int mask) {
        pending += Integer.bitCount(mask & ~column.stale);
        column.stale |= mask;
        Job job = column.job;
        if (job != null && !job.taken)
            synchronized (lock) {
                if (!job.taken) {
                    job.mask |= mask;
                    mask = 0;
                }
            }
        if (mask != 0) {
            column.dirty |= mask;
            if (job == null) await(column);
            changed = true;
        }
    }

    /** Blocks or light changed. Ignores places that no renderer shows. */
    public void touch(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (slots == null) return;
        y0 = Math.max(0, y0);
        y1 = Math.min(ys - 1, y1);
        if (y0 > y1) return;
        int mask = (2 << y1) - (1 << y0);
        boolean hands = !TickSlicer.away();
        for (int z = z0; z <= z1; z++)
            for (int x = x0; x <= x1; x++) {
                int sx = Math.floorMod(x, xs), sz = Math.floorMod(z, zs);
                var column = columns[sz * xs + sx];
                if (column.x != x || column.z != z) continue;
                for (int m = mask; m != 0; m &= m - 1)
                    slots[(sz * ys + Integer.numberOfTrailingZeros(m)) * xs + sx].setDirty(true);
                mark(column, mask);
                // What the player does shows in this frame, with its light. Water that flows and
                // the light of lava may take one more.
                if (hands && (column.shown & mask) != 0 && near(column)) {
                    if (!spreading) handled = System.nanoTime();
                    else if (System.nanoTime() - handled > WAKE_NS) continue;
                    if (column.edited) continue;
                    column.edited = true;
                    edited.add(column);
                }
            }
    }

    private static void releaseJob(Job job) {
        for (int y = 0; y < 16; y++) {
            var mesh = job.built[y];
            if (mesh != null) {
                if (mesh.solid != null) mesh.solid.release();
                if (mesh.translucent != null) mesh.translucent.release();
                job.built[y] = null;
            }
        }
    }

    private boolean resorting;

    public void resorting(boolean active) {
        resorting = active;
    }

    public void touch(ChunkRenderer renderer) {
        if (resorting || slots == null || !(renderer instanceof Slot slot)) return;
        var at = slot.btaopt$position();
        touch(at.x() >> 4, at.y() >> 4, at.z() >> 4, at.x() >> 4, at.y() >> 4, at.z() >> 4);
    }

    private boolean near(Column c) {
        double dx = c.x * 16 + 8 - eyeX, dz = c.z * 16 + 8 - eyeZ;
        return dx * dx + dz * dz <= NEAR;
    }

    /** Sections that BTA would count as dirty. */
    public int pending() {
        return pending;
    }

    // ---- Scheduling. Game thread.

    private boolean collect(Job job, ChunkStreamer stream) {
        int i = 0;
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++) {
                Chunk c;
                if (stream != null) c = stream.resident(job.x + dx, job.z + dz);
                else {
                    probe.set(job.x + dx, job.z + dz);
                    c = world.isChunkLoaded(probe) ? world.getChunk(probe, false) : null;
                }
                if (c == null) return false;
                job.near[i++] = c;
            }
        return true;
    }

    /** BTA only loads the columns that its renderer asks for. */
    private void request() {
        if (waiting.isEmpty() || world.isClientSide) return;
        int x = (int) Math.floor(eyeX / 16),
                z = (int) Math.floor(eyeZ / 16),
                mx = centre.x,
                mz = centre.z,
                rx = xs / 2 + 1,
                rz = zs / 2 + 1;
        long until = System.nanoTime() + 4_000_000;
        // The nearest few, since its queue keeps the order in which it was asked.
        int left = 32;
        for (int r = 0; r <= Math.max(rx, rz) + 2; r++)
            for (int dz = -r; dz <= r; dz++)
                for (int dx = -r; dx <= r; dx += Math.abs(dz) == r || r == 0 ? 1 : 2 * r) {
                    if (Math.abs(x + dx - mx) > rx || Math.abs(z + dz - mz) > rz) continue;
                    probe.set(x + dx, z + dz);
                    if (world.isChunkLoaded(probe)) continue;
                    // The providers without a thread load it right here.
                    world.getChunk(probe, false);
                    if (--left == 0 || System.nanoTime() > until) return;
                }
    }

    private double score(Job job) {
        double dx = job.x * 16 + 8 - eyeX, dz = job.z * 16 + 8 - eyeZ, d = dx * dx + dz * dz;
        // What the player looks at comes first.
        if (d > 1024 && dx * lookX + dz * lookZ < 0.5 * Math.sqrt(d)) d *= 4;
        return d;
    }

    private Job prepare(Column column, ChunkStreamer stream) {
        var job = new Job(column, new Chunk[9]);
        if (!collect(job, stream)) return null;
        job.mask = column.dirty;
        column.dirty = 0;
        column.job = job;
        inFlight++;
        return job;
    }

    private void await(Column column) {
        if (!column.waiting) {
            column.waiting = true;
            column.at = waiting.size();
            waiting.add(column);
        }
        if (!column.ripe) {
            column.ripe = true;
            ripe.add(column);
        }
    }

    private void settle(Column column) {
        column.waiting = false;
        Column last = waiting.remove(waiting.size() - 1);
        if (last == column) return;
        waiting.set(column.at, last);
        last.at = column.at;
    }

    /** A column became resident, which may have been the last one that a mesh next to it needs. Game thread. */
    public static void arrived(World world, int x, int z) {
        var m = running;
        if (m == null || m.world != world || m.slots == null) return;
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++) {
                var column = m.columns[Math.floorMod(z + dz, m.zs) * m.xs + Math.floorMod(x + dx, m.xs)];
                if (column.x == x + dx && column.z == z + dz && column.waiting) m.await(column);
            }
    }

    private void schedule(ChunkStreamer stream) {
        long arrived = stream == null ? arrivals + 1 : stream.published();
        if (stream == null) request();
        double dx = eyeX - sortedX, dz = eyeZ - sortedZ;
        boolean turned = dx * dx + dz * dz > 64;
        if (!changed && arrived == arrivals && !turned) return;
        changed = false;
        arrivals = arrived;
        ArrayList<Job> fresh = null;
        // Any other provider brings its columns without telling.
        if (stream == null) for (Column column : waiting) await(column);
        for (Column column : ripe) {
            column.ripe = false;
            if (!column.waiting) continue;
            if (column.dirty != 0 && column.job == null) {
                var job = prepare(column, stream);
                if (job == null) continue;
                job.score = score(job);
                if (fresh == null) fresh = new ArrayList<>();
                fresh.add(job);
            }
            settle(column);
        }
        ripe.clear();
        if (fresh == null && !turned) return;
        synchronized (lock) {
            if (turned) {
                sortedX = eyeX;
                sortedZ = eyeZ;
                for (int i = 0; i < heapSize; i++) heap[i].score = score(heap[i]);
                heapify();
            }
            if (fresh != null) for (int i = 0, n = fresh.size(); i < n; i++) heapPush(fresh.get(i));
            if (heapSize == 0) return;
        }
        WorkerPool.wake();
    }

    private void show(Job job, ChunkStreamer stream) {
        var column = job.column;
        if (column.job != job) {
            releaseJob(job);
            return;
        }
        column.job = null;
        inFlight--;
        int sx = Math.floorMod(job.x, xs), sz = Math.floorMod(job.z, zs);
        if (column.lags) raise(column, sx, sz);
        for (int m = job.mask; m != 0; m &= m - 1) {
            int y = Integer.numberOfTrailingZeros(m);
            var mesh = job.built[y];
            if (mesh == null || mesh == SectionMesh.RETRY) {
                retries++;
                mesh = build(MeshScratch.game(), job.near, job.x, y, job.z, false);
            }
            int index = (sz * ys + y) * xs + sx;
            var slot = slots[index];
            ((Slot) slot).btaopt$show(mesh, stream);
            VisibleSections.MAIN.show(index, job.x << 4, y << 4, job.z << 4, mesh);
            if ((column.dirty & 1 << y) == 0) {
                slot.setDirty(false);
                column.stale &= ~(1 << y);
                pending--;
            }
            commits++;
        }
        column.shown |= job.mask;
        if (column.dirty != 0) {
            await(column);
            changed = true;
        }
    }

    /** Show finished columns until the time is used up. Always makes some progress. */
    private boolean drain(long until, ChunkStreamer stream) {
        Job job = done.poll();
        if (job == null) return true;
        long start = System.nanoTime(), now;
        do {
            show(job, stream);
            now = System.nanoTime();
            if (now >= until) break;
        } while ((job = done.poll()) != null);
        commitNs += now - start;
        return done.isEmpty();
    }

    /** Finish edits near the player before this frame is drawn. */
    private void rush(ChunkStreamer stream) {
        if (edited.isEmpty()) return;
        long start = System.nanoTime(), limit = start + EDIT_NS;
        sleeper = Thread.currentThread();
        try {
            while (true) {
                boolean fresh = false;
                for (int i = edited.size() - 1; i >= 0; i--) {
                    var column = edited.get(i);
                    Job job = column.job;
                    if (job == null) {
                        if (column.dirty == 0 || (job = prepare(column, stream)) == null) {
                            column.edited = false;
                            edited.set(i, edited.get(edited.size() - 1));
                            edited.remove(edited.size() - 1);
                            continue;
                        }
                        job.rush = true;
                        synchronized (lock) {
                            rush.add(job);
                        }
                        fresh = true;
                        rushes++;
                    } else if (!job.rush)
                        synchronized (lock) {
                            if (!job.taken && heapRemove(job)) {
                                job.rush = true;
                                rush.add(job);
                                fresh = true;
                            }
                        }
                }
                if (edited.isEmpty()) break;
                if (fresh) WorkerPool.alarm();
                Job mine;
                synchronized (lock) {
                    mine = rush.poll();
                    if (mine != null) {
                        mine.taken = true;
                        active++;
                    }
                }
                if (mine != null) run(MeshScratch.game(), mine, false);
                else if (done.isEmpty()) LockSupport.parkNanos(100_000);
                boolean late = false;
                for (Job job; !late && (job = done.poll()) != null; ) {
                    show(job, stream);
                    late = System.nanoTime() > limit;
                }
                if (late || System.nanoTime() > limit) break;
            }
        } finally {
            sleeper = null;
        }
        rushNs += System.nanoTime() - start;
    }

    /** Replaces RenderGlobal.updateDirtyChunks. False asks BTA to call again if the frame has time left. */
    public boolean frame(ICamera camera, World world, ChunkRenderer[] slots, int xs, int ys, int zs) {
        eyeX = camera.getX(1);
        eyeY = camera.getY(1);
        eyeZ = camera.getZ(1);
        double yaw = Math.toRadians(camera.getYRot(1));
        lookX = (float) -Math.sin(yaw);
        lookZ = (float) Math.cos(yaw);
        if (this.slots != slots || this.world != world) adopt(world, slots, xs, ys, zs);
        else if (moved) follow();
        catchUp();
        if (!joined) {
            joined = true;
            WorkerPool.lead(this);
        }
        if (TRACE && System.nanoTime() > traced + 1_000_000_000L) {
            traced = System.nanoTime();
            System.out.println("STREAM_MESHES" + state()
                    + (world.getChunkProvider() instanceof ChunkStreamer p
                            ? " " + p.pipeline().summary()
                            : ""));
        }
        if (pending == 0 && done.isEmpty()) return true;
        var stream = world.getChunkProvider() instanceof ChunkStreamer s ? s : null;
        rush(stream);
        // The same in every frame. A share of the last frame would let slow frames make the next one slower.
        boolean idle = drain(System.nanoTime() + FRAME_NS, stream);
        schedule(stream);
        return idle;
    }

    private int[] drawn, marks;
    private int drawnCount, mark;

    /** Tells BTA's own draw lists what the camera sees. */
    public static void reveal() {
        var m = running;
        var view = VisibleSections.MAIN;
        if (m == null || m.slots == null || m.shownVersion == view.version) return;
        m.shownVersion = view.version;
        int mark = ++m.mark;
        for (int i = 0; i < view.count; i++) m.marks[view.visible[i]] = mark;
        for (int i = 0; i < m.drawnCount; i++)
            if (m.marks[m.drawn[i]] != mark) ((Slot) m.slots[m.drawn[i]]).btaopt$reveal(false);
        m.drawnCount = view.count;
        System.arraycopy(view.visible, 0, m.drawn, 0, view.count);
        for (int i = 0; i < view.count; i++) ((Slot) m.slots[m.drawn[i]]).btaopt$reveal(true);
    }

    private long shownVersion = -1;

    // ---- Workers.

    @Override
    public boolean work(Worker worker, int band) {
        Job job;
        synchronized (lock) {
            if (band == WorkerPool.URGENT) job = rush.poll();
            else if (band == WorkerPool.NORMAL && heapSize > 0) job = heapPop();
            else return false;
            if (job == null) return false;
            job.taken = true;
            active++;
        }
        run(MeshScratch.of(worker), job, true);
        return true;
    }

    private void run(MeshScratch scratch, Job job, boolean worker) {
        long start = System.nanoTime();
        int n = 0;
        try {
            for (int m = job.mask; m != 0 && !job.cancelled; m &= m - 1) {
                int y = Integer.numberOfTrailingZeros(m);
                job.built[y] = build(scratch, job.near, job.x, y, job.z, worker);
                n++;
            }
        } finally {
            if (!job.cancelled) done.add(job);
            else releaseJob(job);
            synchronized (lock) {
                active--;
                jobs++;
                sections += n;
                busyNs += System.nanoTime() - start;
                if (active == 0) lock.notifyAll();
            }
            Thread waiter = sleeper;
            if (worker && waiter != null) LockSupport.unpark(waiter);
        }
    }

    private static boolean reported;

    private SectionMesh build(MeshScratch scratch, Chunk[] near, int x, int y, int z, boolean worker) {
        try {
            return scratch.mesher.build(scratch, world, near, x << 4, y << 4, z << 4, worker);
        } catch (MeshScratch.GameThreadOnly expected) {
            return SectionMesh.RETRY;
        } catch (RuntimeException | AssertionError failure) {
            // A build can race with an edit. The game thread cannot, so there the failure is real.
            if (!worker) throw failure;
            if (!reported || RendererChoice.AUDIT) {
                reported = true;
                System.getLogger("BTA Optimisations")
                        .log(System.Logger.Level.WARNING, "Section will be built again", failure);
            }
            return SectionMesh.RETRY;
        }
    }

    // ---- Reset.

    private void cancel() {
        synchronized (lock) {
            for (int i = 0; i < heapSize; i++) {
                heap[i].cancelled = true;
                heap[i].heapAt = -1;
                heap[i] = null;
            }
            heapSize = 0;
            for (Job job : rush) job.cancelled = true;
            rush.clear();
        }
        for (Column column : columns) {
            Job job = column.job;
            if (job == null) continue;
            job.cancelled = true;
            column.job = null;
            inFlight--;
            column.dirty |= job.mask;
            await(column);
        }
        for (Job j; (j = done.poll()) != null; ) releaseJob(j);
        changed = true;
        boolean interrupted = false;
        synchronized (lock) {
            while (active != 0)
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
        }
        for (Job j; (j = done.poll()) != null; ) releaseJob(j);
        if (interrupted) Thread.currentThread().interrupt();
    }

    /** Stop every build before block models or textures change. Work resumes with the next frame. */
    public static void halt() {
        var meshes = running;
        if (meshes != null && meshes.inFlight != 0 && TickSlicer.self() == meshes.owner) meshes.cancel();
    }

    /** Time the game thread has spent waiting for sections the player just edited. */
    public static long waited() {
        return rushNs;
    }

    /** Everything needed to explain a section that never appears. */
    private String state() {
        var stream = world != null && world.getChunkProvider() instanceof ChunkStreamer s ? s : null;
        var out = new StringBuilder(" pending=" + pending + " waiting=" + waiting.size() + " queue=" + heapSize
                + " flight=" + inFlight + " active=" + active + " done=" + done.size() + " centre=" + centre.x + ","
                + centre.z + " eye=" + eyeX + "," + eyeZ);
        int shown = 0;
        for (Column c : columns)
            if (c.stale != 0 && shown++ < 6) {
                out.append(" [")
                        .append(c.x)
                        .append(',')
                        .append(c.z)
                        .append(" dirty=")
                        .append(Integer.toHexString(c.dirty))
                        .append(" job=")
                        .append(c.job != null)
                        .append(" waiting=")
                        .append(c.waiting)
                        .append(" near=");
                for (int i = 0; i < 9; i++)
                    out.append(stream != null && stream.resident(c.x + i % 3 - 1, c.z + i / 3 - 1) != null ? 1 : 0);
                if (stream != null) out.append(' ').append(stream.pipeline().describe(c.x, c.z));
                out.append(']');
            }
        return out.toString();
    }

    public static String stats() {
        return (running == null || running.columns.length == 0 ? "" : running.state()) + " mesh_jobs=" + jobs
                + " sections=" + sections + " busy_ms=" + busyNs / 1000000 + " shown=" + commits + " show_ms="
                + commitNs / 1000000 + " rushes=" + rushes + " rush_ms=" + rushNs / 1000000 + " retries=" + retries;
    }
}
