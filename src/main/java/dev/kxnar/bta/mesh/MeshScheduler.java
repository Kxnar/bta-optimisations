package dev.kxnar.bta.mesh;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.world.ChunkStreamer;
import java.util.ArrayList;
import java.util.Arrays;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkPos;

/**
 * Decides which sections need a new mesh, and when. {@link MeshJobs} has them built by the workers, one column at a time
 * and the nearest first. The game thread, which is the only one that uses this class, just shows the results.
 *
 * <p>What the player changes nearby is built before the next frame is drawn, as BTA does, but on every core at once.
 */
public final class MeshScheduler {
    /** How long to show new meshes in each frame. */
    private static final long NEW_MESHES_NANOS = Long.getLong("btaopt.meshMicros", 1500) * 1000;
    /** How long a frame waits for what the player has changed. */
    private static final long EDITS_NANOS = Long.getLong("btaopt.editMicros", 4000) * 1000;
    /** BTA rebuilds sections up to this far away without waiting for a later frame. */
    private static final double NEAR_DISTANCE_SQUARED = 2048;
    /** Light belongs to what the player has changed if it changes at most this long after it. */
    private static final long LIGHT_AFTER_EDIT_NANOS = 250_000_000;

    /** Columns to ask of a provider that has no thread of its own, and how long that may take. */
    private static final int MAX_REQUESTS = 32;

    private static final long REQUEST_NANOS = 4_000_000;

    private static final boolean TRACE = Boolean.getBoolean("btaopt.trace");
    private static final long NANOS_BETWEEN_TRACES = 1_000_000_000;

    /** That of BTA's renderer. */
    private static MeshScheduler current;

    private final Thread gameThread = Thread.currentThread();
    private final MeshJobs jobs = new MeshJobs();

    private World world;
    /** Null until there is a world to show. */
    private SectionGrid grid;

    private boolean gridHasMoved, isResorting;

    /** Columns that need a job and have none, usually because a neighbour is still missing. */
    private final ArrayList<MeshColumn> waiting = new ArrayList<>();
    /** The waiting columns for which something has changed since {@link #schedule} last looked. */
    private final ArrayList<MeshColumn> toCheck = new ArrayList<>();
    /** New jobs to hand over under one lock. */
    private final ArrayList<MeshJob> made = new ArrayList<>();

    private final ArrayList<MeshJob> cancelled = new ArrayList<>();
    /** Columns with a change by the player, which this frame should show. */
    private final ArrayList<MeshColumn> edited = new ArrayList<>();

    private long lastEdit = System.nanoTime() - LIGHT_AFTER_EDIT_NANOS;

    private int outdatedSections, unfinishedJobs;
    private boolean needsScheduling;
    /** How many columns the world had received when {@link #schedule} last looked. */
    private long columnsReceived = -1;

    private double eyeX, eyeZ, lookX, lookZ;
    private static final int BLOCKS_BETWEEN_SORTS = 8;
    /** Where the player was when the jobs were last sorted. */
    private double sortedX, sortedZ;

    private long lastTrace;

    public MeshScheduler() {
        current = this;
    }

    // ---- The grid.

    /** BTA has made a new grid. */
    public void setGrid(World world, ChunkRenderer[] sections, int sizeX, int sizeY, int sizeZ) {
        cancelAll();
        AtlasTransparency.refresh();
        waiting.clear();
        toCheck.clear();
        edited.clear();
        outdatedSections = 0;
        gridHasMoved = false;
        this.world = world;
        jobs.setWorld(world);
        grid = new SectionGrid(sections, sizeX, sizeY, sizeZ);
        for (var column : grid.columns) markDirty(column, grid.allSections());
        VisibleSections.MAIN.resize(sizeX, sizeY, sizeZ);
        findCentre();
    }

    private static volatile ChunkPos gridCentre;

    /** The column in the middle of the grid, which trails the player by up to one column. Any thread. */
    public static ChunkPos centreOfGrid() {
        return gridCentre;
    }

    private void findCentre() {
        var corner = grid.lowestCorner();
        gridCentre = new ChunkPos(corner.x + grid.sizeX / 2, corner.z + grid.sizeZ / 2);
        VisibleSections.MAIN.place(corner.x, corner.z);
    }

    /** BTA begins or ends moving parts of its grid, to follow the camera. */
    public void setResorting(boolean isResorting) {
        this.isResorting = isResorting;
        if (!isResorting) gridHasMoved = true;
    }

    /** BTA has only moved the lowest section of this column. */
    public void leaveBehind(int columnIndex) {
        if (grid != null) grid.leaveBehind(columnIndex);
    }

    private void followGrid() {
        gridHasMoved = false;
        VisibleSections.MAIN.takeBack();
        for (var column : grid.columns) {
            if (!grid.followBta(column)) continue;
            if (column.job != null) {
                cancelled.add(column.job);
                column.job = null;
                unfinishedJobs--;
            }
            VisibleSections.MAIN.clearColumn(column.lowestSlot);
            column.shown = 0;
            markDirty(column, grid.allSections());
        }
        jobs.cancelAll(cancelled);
        cancelled.clear();
        findCentre();
    }

    // ---- What is outdated.

    int outdatedSections() {
        return outdatedSections;
    }

    /** Set while the game thread updates light. It cannot tell whose change that light belongs to. */
    public static boolean isSpreadingLight;

    /** Blocks or light have changed in these sections, both ends included. They may be outside the grid. */
    public void blocksChanged(int firstX, int firstY, int firstZ, int lastX, int lastY, int lastZ) {
        if (grid == null) return;
        int bottom = Math.max(0, firstY), top = Math.min(grid.sizeY - 1, lastY);
        if (bottom > top) return;
        // Bits bottom to top. For 1 to 3: 10000 - 00010 = 01110.
        int changed = (2 << top) - (1 << bottom);
        for (int z = firstZ; z <= lastZ; z++) {
            for (int x = firstX; x <= lastX; x++) {
                var column = grid.find(x, z);
                if (column == null) continue;
                for (int y = bottom; y <= top; y++) grid.sections[grid.slot(column, y)].setDirty(true);
                markDirty(column, changed);
                if ((column.shown & changed) != 0 && isByPlayer(column)) markEdited(column);
            }
        }
    }

    void blocksChanged(ChunkRenderer section) {
        // BTA reports sections as changed when it moves them. followGrid takes care of those.
        if (isResorting || !(section instanceof SectionGrid.SectionRenderer view)) return;
        var position = view.btaopt$position();
        int x = position.x() >> 4, y = position.y() >> 4, z = position.z() >> 4;
        blocksChanged(x, y, z, x, y, z);
    }

    private void markDirty(MeshColumn column, int sections) {
        outdatedSections += Integer.bitCount(sections & ~column.outdated);
        column.outdated |= sections;
        // A change after a worker took this column already guarantees another build of these sections.
        if (column.job != null && ((sections & ~column.dirty) == 0 || jobs.extend(column.job, sections))) return;
        column.dirty |= sections;
        if (column.job == null) addWaiting(column);
        needsScheduling = true;
    }

    /**
     * Whether the player made this change, or it is light from such a change. Those have to show in the next frame, while
     * flowing water and the like may take longer.
     */
    private boolean isByPlayer(MeshColumn column) {
        if (TickSlicer.onTickThread()) return false;
        double dx = column.x * 16 + 8 - eyeX, dz = column.z * 16 + 8 - eyeZ;
        if (dx * dx + dz * dz > NEAR_DISTANCE_SQUARED) return false;
        if (isSpreadingLight) return System.nanoTime() - lastEdit <= LIGHT_AFTER_EDIT_NANOS;
        lastEdit = System.nanoTime();
        return true;
    }

    private void markEdited(MeshColumn column) {
        if (column.isEdited) return;
        column.isEdited = true;
        edited.add(column);
    }

    private void addWaiting(MeshColumn column) {
        if (!column.isWaiting) {
            column.isWaiting = true;
            column.waitingIndex = waiting.size();
            waiting.add(column);
        }
        if (!column.needsCheck) {
            column.needsCheck = true;
            toCheck.add(column);
        }
    }

    /** Moves the last entry into the gap, since moving up all the others would be slow. */
    private void removeWaiting(MeshColumn column) {
        column.isWaiting = false;
        var last = waiting.remove(waiting.size() - 1);
        if (last == column) return;
        waiting.set(column.waitingIndex, last);
        last.waitingIndex = column.waitingIndex;
    }

    /** The world has received a column. It may be the last one that a neighbour was waiting for. */
    public static void columnArrived(World world, int x, int z) {
        var meshes = current;
        if (meshes == null || meshes.world != world || meshes.grid == null) return;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                var column = meshes.grid.find(x + dx, z + dz);
                if (column != null && column.isWaiting) meshes.addWaiting(column);
            }
        }
    }

    // ---- Once per frame.

    /**
     * Takes the place of BTA's {@code RenderGlobal.updateDirtyChunks}.
     *
     * @return false asks BTA to call again if the frame has time left
     */
    public boolean frame(ICamera camera, World world, ChunkRenderer[] sections, int sizeX, int sizeY, int sizeZ) {
        eyeX = camera.getX(1);
        eyeZ = camera.getZ(1);
        double yaw = Math.toRadians(camera.getYRot(1));
        lookX = -Math.sin(yaw);
        lookZ = Math.cos(yaw);
        if (grid == null || grid.sections != sections || this.world != world) {
            setGrid(world, sections, sizeX, sizeY, sizeZ);
        } else if (gridHasMoved) {
            followGrid();
        }
        grid.raiseSome();
        // Null on a server, for example, which has another provider.
        var streamer = world.getChunkProvider() instanceof ChunkStreamer s ? s : null;
        if (TRACE) trace(streamer);
        if (outdatedSections == 0 && !jobs.hasFinished()) return true;
        finishEdits(streamer);
        // A fixed budget. A share of the last frame's time would let one slow frame make the next one slow, too.
        showFinished(System.nanoTime() + NEW_MESHES_NANOS, streamer, false);
        boolean isIdle = !jobs.hasFinished();
        schedule(streamer);
        return isIdle;
    }

    // ---- New jobs.

    private void schedule(ChunkStreamer streamer) {
        if (streamer == null) requestMissingColumns();
        double dx = eyeX - sortedX, dz = eyeZ - sortedZ;
        if (dx * dx + dz * dz > BLOCKS_BETWEEN_SORTS * BLOCKS_BETWEEN_SORTS) {
            sortedX = eyeX;
            sortedZ = eyeZ;
            jobs.updateDistances(this::distanceTo);
        }
        // Other providers do not tell when a column arrives.
        boolean newColumns = streamer == null || streamer.publishedCount() != columnsReceived;
        if (!needsScheduling && !newColumns) return;
        needsScheduling = false;
        if (streamer != null) columnsReceived = streamer.publishedCount();
        else for (var column : waiting) addWaiting(column);

        for (var column : toCheck) {
            column.needsCheck = false;
            if (!column.isWaiting) continue;
            if (column.dirty != 0 && column.job == null) {
                var job = createJob(column, streamer);
                if (job == null) continue;
                job.distance = distanceTo(job);
                made.add(job);
            }
            removeWaiting(column);
        }
        toCheck.clear();
        if (!made.isEmpty()) {
            jobs.add(made);
            made.clear();
        }
    }

    /** A failed attempt should neither allocate another array nor keep unloaded chunks alive. */
    private Chunk[] neighbours = new Chunk[9];

    /** Returns null if a neighbour is missing. */
    private MeshJob createJob(MeshColumn column, ChunkStreamer streamer) {
        for (int i = 0; i < neighbours.length; i++) {
            neighbours[i] = findChunk(column.x + i % 3 - 1, column.z + i / 3 - 1, streamer);
            if (neighbours[i] == null) {
                Arrays.fill(neighbours, 0, i, null);
                return null;
            }
        }
        var job = new MeshJob(column, neighbours, column.dirty);
        neighbours = new Chunk[9];
        column.dirty = 0;
        column.job = job;
        unfinishedJobs++;
        return job;
    }

    private Chunk findChunk(int x, int z, ChunkStreamer streamer) {
        if (streamer != null) return streamer.peek(x, z);
        var position = new ChunkPos(x, z);
        return world.isChunkLoaded(position) ? world.getChunk(position, false) : null;
    }

    /** The squared distance in blocks, times four behind the player's back, so that those jobs come later. */
    private double distanceTo(MeshJob job) {
        double dx = job.x * 16 + 8 - eyeX, dz = job.z * 16 + 8 - eyeZ;
        double distance = dx * dx + dz * dz;
        double dot = dx * lookX + dz * lookZ;
        boolean isInView = distance <= 32 * 32 || dot >= 0 && dot * dot >= 0.25 * distance;
        return isInView ? distance : 4 * distance;
    }

    /**
     * BTA's own providers only load a column when the renderer asks for it. This asks for the nearest ones, in rings
     * around the player.
     */
    private void requestMissingColumns() {
        if (waiting.isEmpty() || world.isClientSide) return;
        int x = (int) Math.floor(eyeX / 16), z = (int) Math.floor(eyeZ / 16);
        int reachX = grid.sizeX / 2 + 1, reachZ = grid.sizeZ / 2 + 1;
        long limit = System.nanoTime() + REQUEST_NANOS;
        int requests = 0;
        for (int radius = 0; radius <= Math.max(reachX, reachZ) + 2; radius++) {
            for (int dz = -radius; dz <= radius; dz++) {
                boolean isWholeRow = Math.abs(dz) == radius;
                for (int dx = -radius; dx <= radius; dx += isWholeRow ? 1 : 2 * radius) {
                    var position = new ChunkPos(x + dx, z + dz);
                    if (Math.abs(position.x - gridCentre.x) > reachX) continue;
                    if (Math.abs(position.z - gridCentre.z) > reachZ) continue;
                    if (world.isChunkLoaded(position)) continue;
                    // Some providers load it right here.
                    world.getChunk(position, false);
                    if (++requests == MAX_REQUESTS || System.nanoTime() > limit) return;
                }
            }
        }
    }

    // ---- Results.

    /** While waiting for edits, do not spend their budget uploading unrelated terrain. */
    private void showFinished(long limit, ChunkStreamer streamer, boolean editsOnly) {
        for (MeshJob job; (job = jobs.takeFinished(editsOnly)) != null; ) {
            show(job, streamer, limit);
            if (System.nanoTime() >= limit) break;
        }
    }

    private void show(MeshJob job, ChunkStreamer streamer, long limit) {
        var column = job.column;
        if (column.job != job) {
            job.releaseResults();
            return;
        }
        grid.raise(column);
        int uploaded = 0;
        // rest & rest - 1 clears the lowest bit, so this visits each bit that is set.
        for (int rest = job.sections; rest != 0; rest &= rest - 1) {
            int y = Integer.numberOfTrailingZeros(rest), slot = grid.slot(column, y);
            var mesh = job.built[y];
            job.built[y] = null;
            boolean rebuild = mesh == null || mesh == SectionMesh.RETRY;
            if (rebuild) mesh = jobs.build(MeshScratch.ofGameThread(), job, y, false);
            grid.view(slot).btaopt$show(mesh, streamer);
            VisibleSections.MAIN.show(slot, job.x << 4, y << 4, job.z << 4, mesh);
            column.shown |= 1 << y;
            if ((column.dirty >> y & 1) == 0) {
                grid.sections[slot].setDirty(false);
                column.outdated &= ~(1 << y);
                outdatedSections--;
            }
            uploaded++;
            int remaining = rest & (rest - 1);
            if (remaining != 0 && (rebuild || uploaded % 4 == 0) && System.nanoTime() >= limit) {
                job.sections = remaining;
                jobs.resumeNext(job);
                return;
            }
        }
        column.job = null;
        unfinishedJobs--;
        if (column.dirty == 0) return;
        addWaiting(column);
        needsScheduling = true;
    }

    /** Shows what the player has changed, if that does not take too long. */
    private void finishEdits(ChunkStreamer streamer) {
        if (edited.isEmpty()) return;
        long limit = System.nanoTime() + EDITS_NANOS;
        while (true) {
            edited.removeIf(column -> !hurry(column, streamer));
            if (edited.isEmpty()) return;
            jobs.helpWithUrgentJobs();
            showFinished(limit, streamer, true);
            if (System.nanoTime() > limit) return;
        }
    }

    /** Has a column built before all others. Returns false once there is nothing left to do. */
    private boolean hurry(MeshColumn column, ChunkStreamer streamer) {
        if (column.job != null) {
            jobs.makeUrgent(column.job);
            return true;
        }
        var job = column.dirty == 0 ? null : createJob(column, streamer);
        if (job != null) jobs.addUrgent(job);
        else column.isEdited = false;
        return job != null;
    }

    // ---- Stopping.

    /** Stops every build. Work goes on with the next frame. */
    private void cancelAll() {
        if (grid != null) {
            for (var column : grid.columns) {
                if (column.job == null) continue;
                column.dirty |= column.job.sections;
                column.job.isCancelled = true;
                column.job = null;
                addWaiting(column);
            }
        }
        unfinishedJobs = 0;
        needsScheduling = true;
        jobs.cancelAll();
    }

    /** Has to be called before block models or textures change, which the workers read. */
    public static void stopAll() {
        var meshes = current;
        if (meshes == null || meshes.unfinishedJobs == 0) return;
        if (TickSlicer.logicalThread() == meshes.gameThread) meshes.cancelAll();
    }

    // ---- What the camera sees.

    /** Passes {@link VisibleSections} on to BTA's own draw lists. */
    public static void updateVisibility() {
        if (current != null && current.grid != null) current.grid.reveal(VisibleSections.MAIN);
    }

    // ---- For the option trace.

    private void trace(ChunkStreamer streamer) {
        long now = System.nanoTime();
        if (now < lastTrace + NANOS_BETWEEN_TRACES) return;
        lastTrace = now;
        var line = new StringBuilder("[BTA Optimisations] Meshes: outdated=" + outdatedSections + " columns waiting="
                + waiting.size() + " jobs=" + unfinishedJobs + " " + jobs.describe());
        if (streamer != null)
            line.append(" chunks: ").append(streamer.pipeline().summary());
        // The first few columns that are not done, and what they lack.
        var late = Arrays.stream(grid.columns)
                .filter(column -> column.outdated != 0)
                .limit(4)
                .toList();
        for (var column : late) {
            line.append(" [%d,%d dirty=%x job=%b waiting=%b neighbours="
                    .formatted(column.x, column.z, column.dirty, column.job != null, column.isWaiting));
            for (int i = 0; i < 9; i++) {
                line.append(findChunk(column.x + i % 3 - 1, column.z + i / 3 - 1, streamer) != null ? 1 : 0);
            }
            if (streamer != null) line.append(' ').append(streamer.pipeline().describe(column.x, column.z));
            line.append(']');
        }
        System.out.println(line);
    }
}
