package dev.kxnar.bta.mesh;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.threads.Worker;
import dev.kxnar.bta.threads.WorkerPool;
import dev.kxnar.bta.world.ChunkStreamer;
import java.util.ArrayDeque;
import java.util.ArrayList;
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
    public interface SectionRenderer {
        void btaopt$show(SectionMesh mesh, ChunkStreamer provider);

        void btaopt$reveal(boolean visible);

        TilePosc btaopt$position();
    }

    private static final long NEW_MESHES_NANOS = Long.getLong("btaopt.meshMicros", 1500) * 1000;
    private static final long EDITS_NANOS = Long.getLong("btaopt.editMicros", 4000) * 1000;
    /** BTA rebuilds sections up to this far away without waiting for a later frame. */
    private static final double NEAR_DISTANCE_SQUARED = 2048;

    private static final boolean TRACE = Boolean.getBoolean("btaopt.trace");
    private long lastTrace;
    private static MeshScheduler running;

    private final Object lock = new Object();
    private final MeshJobQueue queue = new MeshJobQueue();
    /** Jobs that the current frame waits for. */
    private final ArrayDeque<MeshJob> urgentJobs = new ArrayDeque<>();

    private final ConcurrentLinkedQueue<MeshJob> done = new ConcurrentLinkedQueue<>();
    private int runningJobs;
    private volatile Thread gameThreadWaiting;

    private World world;
    private ChunkRenderer[] renderers;
    private MeshColumn[] columns = new MeshColumn[0];
    private int sizeX, sizeY, sizeZ;
    private boolean gridMoved, joined;
    private final ArrayList<MeshColumn> waiting = new ArrayList<>();
    /** Those of them for which something changed since they were last looked at. */
    private final ArrayList<MeshColumn> toRecheck = new ArrayList<>();

    private final ArrayList<MeshColumn> editedColumns = new ArrayList<>();
    /** Light belongs to an edit if it changes at most this long after it. */
    private static final long LIGHT_AFTER_EDIT_NANOS = 250_000_000;

    private long lastEdit = System.nanoTime() - LIGHT_AFTER_EDIT_NANOS;
    /** The game thread works off changes of light, whoever made them. */
    public static boolean spreadingLight;

    private int outdatedSections, unfinishedJobs;
    private final Thread gameThread = Thread.currentThread();
    private double eyeX, eyeY, eyeZ, sortedX, sortedZ;
    private float lookX, lookZ;
    private long columnsSeen = -1;
    private boolean needsScheduling;
    private final ChunkPos probe = new ChunkPos();
    private static long jobs, sections, busyNs, commitNs, commits, rushes, rushNs, retries;

    public MeshScheduler() {
        running = this;
    }

    // ---- Dirty tracking. Game thread.

    /** BTA replaced its renderer grid. */
    public void setGrid(World world, ChunkRenderer[] slots, int xs, int ys, int zs) {
        cancelAll();
        AtlasTransparency.refresh();
        this.world = world;
        this.renderers = slots;
        this.sizeX = xs;
        this.sizeY = ys;
        this.sizeZ = zs;
        waiting.clear();
        toRecheck.clear();
        editedColumns.clear();
        outdatedSections = 0;
        columns = new MeshColumn[xs * zs];
        lagIndex = 0;
        for (int z = 0; z < zs; z++)
            for (int x = 0; x < xs; x++) {
                var column = columns[z * xs + x] = new MeshColumn();
                setPosition(column, x, z);
            }
        gridMoved = false;
        for (var slot : slots) ((SectionRenderer) slot).btaopt$reveal(false);
        drawn = new int[slots.length];
        marks = new int[slots.length];
        drawnCount = 0;
        VisibleSections.MAIN.resize(xs, ys, zs);
        updateCentre();
    }

    private static volatile ChunkPos gridCentre;
    /** The column in the middle of the renderer grid, which trails the player by up to one column. */
    public static ChunkPos centreOfGrid() {
        return gridCentre;
    }

    private void updateCentre() {
        int x = Integer.MAX_VALUE, z = Integer.MAX_VALUE;
        for (MeshColumn column : columns) {
            x = Math.min(x, column.x);
            z = Math.min(z, column.z);
        }
        gridCentre = new ChunkPos(x + sizeX / 2, z + sizeZ / 2);
        VisibleSections.MAIN.place(x, z);
    }

    private TilePosc cornerOf(int x, int z) {
        return ((SectionRenderer) renderers[z * sizeY * sizeX + x]).btaopt$position();
    }

    private void setPosition(MeshColumn column, int x, int z) {
        var pos = cornerOf(x, z);
        column.x = pos.x() >> 4;
        column.z = pos.z() >> 4;
        column.shown = 0;
        markDirty(column, (1 << sizeY) - 1);
    }

    /** BTA moved part of its grid to follow the camera. */
    public void gridMoved() {
        gridMoved = true;
    }

    private void followGrid() {
        gridMoved = false;
        VisibleSections.MAIN.takeBack();
        for (int z = 0; z < sizeZ; z++)
            for (int x = 0; x < sizeX; x++) {
                var column = columns[z * sizeX + x];
                var pos = cornerOf(x, z);
                if (column.x == pos.x() >> 4 && column.z == pos.z() >> 4) continue;
                cancelJob(column);
                VisibleSections.MAIN.clearColumn(z * sizeY * sizeX + x);
                setPosition(column, x, z);
            }
        updateCentre();
    }

    /** All but the lowest section of this column of the grid stay where they were for now. */
    public void lag(int column) {
        // BTA also sorts a new grid, before this knows it. All columns of that one count as late.
        if (column < columns.length) columns[column].sectionsLag = true;
        lagIndex = 0;
    }
    /** Up to where every column of the grid has all its sections in place. */
    private int lagIndex;

    /** Moving all of them at once takes 20 ms at render distance 24. */
    private void raiseLaggingColumns() {
        for (int left = 48; lagIndex < columns.length && left > 0; lagIndex++)
            if (columns[lagIndex].sectionsLag) {
                raiseSections(columns[lagIndex], lagIndex % sizeX, lagIndex / sizeX);
                left--;
            }
    }

    private void raiseSections(MeshColumn column, int x, int z) {
        column.sectionsLag = false;
        for (int y = 1; y < sizeY; y++) {
            var slot = renderers[(z * sizeY + y) * sizeX + x];
            slot.reset();
            slot.setPos(column.x << 4, y << 4, column.z << 4);
            slot.setDirty(true);
        }
    }

    private void cancelJob(MeshColumn column) {
        MeshJob job = column.job;
        if (job == null) return;
        column.job = null;
        job.cancelled = true;
        unfinishedJobs--;
        synchronized (lock) {
            if (!job.taken) {
                if (job.urgent) urgentJobs.remove(job);
                else queue.remove(job);
            }
        }
    }

    private void markDirty(MeshColumn column, int mask) {
        outdatedSections += Integer.bitCount(mask & ~column.outdated);
        column.outdated |= mask;
        MeshJob job = column.job;
        if (job != null && !job.taken)
            synchronized (lock) {
                if (!job.taken) {
                    job.sections |= mask;
                    mask = 0;
                }
            }
        if (mask != 0) {
            column.dirty |= mask;
            if (job == null) addWaiting(column);
            needsScheduling = true;
        }
    }

    /** Blocks or light changed. Ignores places that no renderer shows. */
    public void blocksChanged(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (renderers == null) return;
        y0 = Math.max(0, y0);
        y1 = Math.min(sizeY - 1, y1);
        if (y0 > y1) return;
        int mask = (2 << y1) - (1 << y0);
        boolean hands = !TickSlicer.onTickThread();
        for (int z = z0; z <= z1; z++)
            for (int x = x0; x <= x1; x++) {
                int sx = Math.floorMod(x, sizeX), sz = Math.floorMod(z, sizeZ);
                var column = columns[sz * sizeX + sx];
                if (column.x != x || column.z != z) continue;
                for (int m = mask; m != 0; m &= m - 1)
                    renderers[(sz * sizeY + Integer.numberOfTrailingZeros(m)) * sizeX + sx].setDirty(true);
                markDirty(column, mask);
                // What the player does shows in this frame, with its light. Water that flows and
                // the light of lava may take one more.
                if (hands && (column.shown & mask) != 0 && isNearPlayer(column)) {
                    if (!spreadingLight) lastEdit = System.nanoTime();
                    else if (System.nanoTime() - lastEdit > LIGHT_AFTER_EDIT_NANOS) continue;
                    if (column.edited) continue;
                    column.edited = true;
                    editedColumns.add(column);
                }
            }
    }

    private boolean resorting;

    public void resorting(boolean active) {
        resorting = active;
    }

    public void blocksChanged(ChunkRenderer renderer) {
        if (resorting || renderers == null || !(renderer instanceof SectionRenderer slot)) return;
        var pos = slot.btaopt$position();
        blocksChanged(pos.x() >> 4, pos.y() >> 4, pos.z() >> 4, pos.x() >> 4, pos.y() >> 4, pos.z() >> 4);
    }

    private boolean isNearPlayer(MeshColumn column) {
        double dx = column.x * 16 + 8 - eyeX, dz = column.z * 16 + 8 - eyeZ;
        return dx * dx + dz * dz <= NEAR_DISTANCE_SQUARED;
    }

    /** Sections that BTA would count as dirty. */
    public int outdatedSections() {
        return outdatedSections;
    }

    // ---- Scheduling. Game thread.

    private boolean findNeighbours(MeshJob job, ChunkStreamer stream) {
        int i = 0;
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++) {
                Chunk chunk;
                if (stream != null) chunk = stream.peek(job.x + dx, job.z + dz);
                else {
                    probe.set(job.x + dx, job.z + dz);
                    chunk = world.isChunkLoaded(probe) ? world.getChunk(probe, false) : null;
                }
                if (chunk == null) return false;
                job.neighbours[i++] = chunk;
            }
        return true;
    }

    /** BTA only loads the columns that its renderer asks for. */
    private void requestMissingColumns() {
        if (waiting.isEmpty() || world.isClientSide) return;
        int x = (int) Math.floor(eyeX / 16),
                z = (int) Math.floor(eyeZ / 16),
                mx = gridCentre.x,
                mz = gridCentre.z,
                rx = sizeX / 2 + 1,
                rz = sizeZ / 2 + 1;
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

    private double distanceTo(MeshJob job) {
        double dx = job.x * 16 + 8 - eyeX, dz = job.z * 16 + 8 - eyeZ, d = dx * dx + dz * dz;
        // What the player looks at comes first.
        if (d > 1024 && dx * lookX + dz * lookZ < 0.5 * Math.sqrt(d)) d *= 4;
        return d;
    }

    private MeshJob createJob(MeshColumn column, ChunkStreamer stream) {
        var job = new MeshJob(column);
        if (!findNeighbours(job, stream)) return null;
        job.sections = column.dirty;
        column.dirty = 0;
        column.job = job;
        unfinishedJobs++;
        return job;
    }

    private void addWaiting(MeshColumn column) {
        if (!column.waiting) {
            column.waiting = true;
            column.waitingIndex = waiting.size();
            waiting.add(column);
        }
        if (!column.recheck) {
            column.recheck = true;
            toRecheck.add(column);
        }
    }

    private void removeWaiting(MeshColumn column) {
        column.waiting = false;
        MeshColumn last = waiting.remove(waiting.size() - 1);
        if (last == column) return;
        waiting.set(column.waitingIndex, last);
        last.waitingIndex = column.waitingIndex;
    }

    /** A column became resident, which may have been the last one that a mesh next to it needs. Game thread. */
    public static void columnArrived(World world, int x, int z) {
        var m = running;
        if (m == null || m.world != world || m.renderers == null) return;
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++) {
                var column = m.columns[Math.floorMod(z + dz, m.sizeZ) * m.sizeX + Math.floorMod(x + dx, m.sizeX)];
                if (column.x == x + dx && column.z == z + dz && column.waiting) m.addWaiting(column);
            }
    }

    private void schedule(ChunkStreamer stream) {
        long arrived = stream == null ? columnsSeen + 1 : stream.publishedCount();
        if (stream == null) requestMissingColumns();
        double dx = eyeX - sortedX, dz = eyeZ - sortedZ;
        boolean turned = dx * dx + dz * dz > 64;
        if (!needsScheduling && arrived == columnsSeen && !turned) return;
        needsScheduling = false;
        columnsSeen = arrived;
        ArrayList<MeshJob> fresh = null;
        // Any other provider brings its columns without telling.
        if (stream == null) for (MeshColumn column : waiting) addWaiting(column);
        for (MeshColumn column : toRecheck) {
            column.recheck = false;
            if (!column.waiting) continue;
            if (column.dirty != 0 && column.job == null) {
                var job = createJob(column, stream);
                if (job == null) continue;
                job.distance = distanceTo(job);
                if (fresh == null) fresh = new ArrayList<>();
                fresh.add(job);
            }
            removeWaiting(column);
        }
        toRecheck.clear();
        if (fresh == null && !turned) return;
        synchronized (lock) {
            if (turned) {
                sortedX = eyeX;
                sortedZ = eyeZ;
                queue.updateDistances(this::distanceTo);
            }
            if (fresh != null) for (int i = 0, n = fresh.size(); i < n; i++) queue.add(fresh.get(i));
            if (queue.isEmpty()) return;
        }
        WorkerPool.wake();
    }

    private void showResults(MeshJob job, ChunkStreamer stream) {
        var column = job.column;
        if (column.job != job) {
            job.releaseResults();
            return;
        }
        column.job = null;
        unfinishedJobs--;
        int sx = Math.floorMod(job.x, sizeX), sz = Math.floorMod(job.z, sizeZ);
        if (column.sectionsLag) raiseSections(column, sx, sz);
        for (int m = job.sections; m != 0; m &= m - 1) {
            int y = Integer.numberOfTrailingZeros(m);
            var mesh = job.built[y];
            if (mesh == null || mesh == SectionMesh.RETRY) {
                retries++;
                mesh = build(MeshScratch.game(), job.neighbours, job.x, y, job.z, false);
            }
            int index = (sz * sizeY + y) * sizeX + sx;
            var slot = renderers[index];
            ((SectionRenderer) slot).btaopt$show(mesh, stream);
            VisibleSections.MAIN.show(index, job.x << 4, y << 4, job.z << 4, mesh);
            if ((column.dirty & 1 << y) == 0) {
                slot.setDirty(false);
                column.outdated &= ~(1 << y);
                outdatedSections--;
            }
            commits++;
        }
        column.shown |= job.sections;
        if (column.dirty != 0) {
            addWaiting(column);
            needsScheduling = true;
        }
    }

    /** Show finished columns until the time is used up. Always makes some progress. */
    private boolean showFinished(long until, ChunkStreamer stream) {
        MeshJob job = done.poll();
        if (job == null) return true;
        long start = System.nanoTime(), now;
        do {
            showResults(job, stream);
            now = System.nanoTime();
            if (now >= until) break;
        } while ((job = done.poll()) != null);
        commitNs += now - start;
        return done.isEmpty();
    }

    /** Finish edits near the player before this frame is drawn. */
    private void finishEdits(ChunkStreamer stream) {
        if (editedColumns.isEmpty()) return;
        long start = System.nanoTime(), limit = start + EDITS_NANOS;
        gameThreadWaiting = Thread.currentThread();
        try {
            while (true) {
                boolean fresh = false;
                for (int i = editedColumns.size() - 1; i >= 0; i--) {
                    var column = editedColumns.get(i);
                    MeshJob job = column.job;
                    if (job == null) {
                        if (column.dirty == 0 || (job = createJob(column, stream)) == null) {
                            column.edited = false;
                            editedColumns.set(i, editedColumns.get(editedColumns.size() - 1));
                            editedColumns.remove(editedColumns.size() - 1);
                            continue;
                        }
                        job.urgent = true;
                        synchronized (lock) {
                            urgentJobs.add(job);
                        }
                        fresh = true;
                        rushes++;
                    } else if (!job.urgent)
                        synchronized (lock) {
                            if (!job.taken && queue.remove(job)) {
                                job.urgent = true;
                                urgentJobs.add(job);
                                fresh = true;
                            }
                        }
                }
                if (editedColumns.isEmpty()) break;
                if (fresh) WorkerPool.wakeForUrgentJob();
                MeshJob mine;
                synchronized (lock) {
                    mine = urgentJobs.poll();
                    if (mine != null) {
                        mine.taken = true;
                        runningJobs++;
                    }
                }
                if (mine != null) run(MeshScratch.game(), mine, false);
                else if (done.isEmpty()) LockSupport.parkNanos(100_000);
                boolean late = false;
                for (MeshJob job; !late && (job = done.poll()) != null; ) {
                    showResults(job, stream);
                    late = System.nanoTime() > limit;
                }
                if (late || System.nanoTime() > limit) break;
            }
        } finally {
            gameThreadWaiting = null;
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
        if (this.renderers != slots || this.world != world) setGrid(world, slots, xs, ys, zs);
        else if (gridMoved) followGrid();
        raiseLaggingColumns();
        if (!joined) {
            joined = true;
            WorkerPool.joinFirst(this);
        }
        if (TRACE && System.nanoTime() > lastTrace + 1_000_000_000L) {
            lastTrace = System.nanoTime();
            System.out.println("STREAM_MESHES" + state()
                    + (world.getChunkProvider() instanceof ChunkStreamer p
                            ? " " + p.pipeline().summary()
                            : ""));
        }
        if (outdatedSections == 0 && done.isEmpty()) return true;
        var stream = world.getChunkProvider() instanceof ChunkStreamer s ? s : null;
        finishEdits(stream);
        // The same in every frame. A share of the last frame would let slow frames make the next one slower.
        boolean idle = showFinished(System.nanoTime() + NEW_MESHES_NANOS, stream);
        schedule(stream);
        return idle;
    }

    private int[] drawn, marks;
    private int drawnCount, drawnMark;

    /** Tells BTA's own draw lists what the camera sees. */
    public static void updateVisibility() {
        var m = running;
        var view = VisibleSections.MAIN;
        if (m == null || m.renderers == null || m.shownVersion == view.version) return;
        m.shownVersion = view.version;
        int[] visible = view.visible.slots;
        int count = view.visible.count, mark = ++m.drawnMark;
        for (int i = 0; i < count; i++) m.marks[visible[i]] = mark;
        for (int i = 0; i < m.drawnCount; i++)
            if (m.marks[m.drawn[i]] != mark) ((SectionRenderer) m.renderers[m.drawn[i]]).btaopt$reveal(false);
        m.drawnCount = count;
        System.arraycopy(visible, 0, m.drawn, 0, count);
        for (int i = 0; i < count; i++) ((SectionRenderer) m.renderers[m.drawn[i]]).btaopt$reveal(true);
    }

    private long shownVersion = -1;

    // ---- Workers.

    @Override
    public boolean work(Worker worker, int kind) {
        MeshJob job;
        synchronized (lock) {
            if (kind == WorkerPool.URGENT) job = urgentJobs.poll();
            else if (kind == WorkerPool.NORMAL && !queue.isEmpty()) job = queue.takeNearest();
            else return false;
            if (job == null) return false;
            job.taken = true;
            runningJobs++;
        }
        run(MeshScratch.of(worker), job, true);
        return true;
    }

    private void run(MeshScratch scratch, MeshJob job, boolean worker) {
        long start = System.nanoTime();
        int n = 0;
        try {
            for (int m = job.sections; m != 0 && !job.cancelled; m &= m - 1) {
                int y = Integer.numberOfTrailingZeros(m);
                job.built[y] = build(scratch, job.neighbours, job.x, y, job.z, worker);
                n++;
            }
        } finally {
            if (!job.cancelled) done.add(job);
            else job.releaseResults();
            synchronized (lock) {
                runningJobs--;
                jobs++;
                sections += n;
                busyNs += System.nanoTime() - start;
                if (runningJobs == 0) lock.notifyAll();
            }
            Thread waiter = gameThreadWaiting;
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

    private void cancelAll() {
        synchronized (lock) {
            queue.cancelAll();
            for (MeshJob job : urgentJobs) job.cancelled = true;
            urgentJobs.clear();
        }
        for (MeshColumn column : columns) {
            MeshJob job = column.job;
            if (job == null) continue;
            job.cancelled = true;
            column.job = null;
            unfinishedJobs--;
            column.dirty |= job.sections;
            addWaiting(column);
        }
        for (MeshJob j; (j = done.poll()) != null; ) j.releaseResults();
        needsScheduling = true;
        boolean interrupted = false;
        synchronized (lock) {
            while (runningJobs != 0)
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
        }
        for (MeshJob j; (j = done.poll()) != null; ) j.releaseResults();
        if (interrupted) Thread.currentThread().interrupt();
    }

    /** Stop every build before block models or textures change. Work resumes with the next frame. */
    public static void stopAll() {
        var meshes = running;
        if (meshes != null && meshes.unfinishedJobs != 0 && TickSlicer.logicalThread() == meshes.gameThread)
            meshes.cancelAll();
    }

    /** Time the game thread has spent waiting for sections the player just edited. */
    public static long editNanos() {
        return rushNs;
    }

    /** Everything needed to explain a section that never appears. */
    private String state() {
        var stream = world != null && world.getChunkProvider() instanceof ChunkStreamer s ? s : null;
        var out = new StringBuilder(
                " pending=" + outdatedSections + " waiting=" + waiting.size() + " queue=" + queue.size()
                        + " flight=" + unfinishedJobs + " active=" + runningJobs + " done=" + done.size() + " centre="
                        + gridCentre.x + ","
                        + gridCentre.z + " eye=" + eyeX + "," + eyeZ);
        int shown = 0;
        for (MeshColumn column : columns)
            if (column.outdated != 0 && shown++ < 6) {
                out.append(" [")
                        .append(column.x)
                        .append(',')
                        .append(column.z)
                        .append(" dirty=")
                        .append(Integer.toHexString(column.dirty))
                        .append(" job=")
                        .append(column.job != null)
                        .append(" waiting=")
                        .append(column.waiting)
                        .append(" near=");
                for (int i = 0; i < 9; i++)
                    out.append(
                            stream != null && stream.peek(column.x + i % 3 - 1, column.z + i / 3 - 1) != null ? 1 : 0);
                if (stream != null) out.append(' ').append(stream.pipeline().describe(column.x, column.z));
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
