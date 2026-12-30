package dev.kxnar.bta.worldgen;

import static dev.kxnar.bta.worldgen.Column.DECORATED;
import static dev.kxnar.bta.worldgen.Column.EMPTY;
import static dev.kxnar.bta.worldgen.Column.IN_EMPTY_LIST;
import static dev.kxnar.bta.worldgen.Column.IN_NO_LIST;
import static dev.kxnar.bta.worldgen.Column.LIT;
import static dev.kxnar.bta.worldgen.Column.LIVE;
import static dev.kxnar.bta.worldgen.Column.TERRAIN;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;

/**
 * All columns of a {@link ChunkPipeline}, how far each has come, and which job is next. Hold the lock of the pipeline to
 * use it, except for {@link #noneFinished}.
 *
 * <p>Each column counts how many of its neighbours have reached a stage, so that nobody has to look around to see whether a
 * job can start. {@link #setStage} updates those counts and moves the column to the right list.
 */
final class ColumnGraph {
    record Pick(Column column, ColumnJob job) {}

    private final SaveBacklog saves;
    private final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>(8192);
    private LoadArea area = LoadArea.NOTHING;

    /** Columns with terrain but without light. */
    private final ArrayList<Column> inProgress = new ArrayList<>();
    /** Indices in inProgress whose neighbours have reached the required stage, or which have distant writes. */
    private final BitSet candidates = new BitSet();
    // Empty and finished columns have a fixed priority until the view moves. In-progress columns
    // depend on nearby jobs, so check just their candidate bits in list order to preserve ties.
    private final ColumnHeap empty = new ColumnHeap(Column.EMPTY_HEAP);
    private final ColumnHeap finished = new ColumnHeap(Column.FINISHED_HEAP);
    /** Includes columns reserved by workers, which have left the heap. */
    private int emptyCount;
    /** Whether nothing in {@link #finished} is wanted. */
    private volatile boolean noneFinished = true;

    /** Writes to columns that are not in the graph. */
    private final Long2ObjectOpenHashMap<List<DistantWrites>> writesWithoutColumn = new Long2ObjectOpenHashMap<>();

    ColumnGraph(SaveBacklog saves) {
        this.saves = saves;
    }

    /**
     * Both coordinates in one long, x in the upper 32 bits and z in the lower. The mask is there because a negative int
     * becomes a long whose upper bits are all 1, and those would overwrite x.
     */
    static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    Column get(int x, int z) {
        return columns.get(key(x, z));
    }

    Collection<Column> all() {
        return columns.values();
    }

    int size() {
        return columns.size();
    }

    int unfinishedCount() {
        return inProgress.size() + emptyCount;
    }

    int finishedCount() {
        return finished.size();
    }

    LoadArea area() {
        return area;
    }

    void setArea(LoadArea area) {
        LoadArea previous = this.area;
        this.area = area;
        empty.markDirty();
        finished.markDirty();
        noneFinished = finished.isEmpty();
        if (area.hasPlayer()) {
            int radius = area.radius() + ChunkPipeline.TERRAIN_RING;
            if (previous.hasPlayer() && area.radius() == previous.radius())
                extendSquare(area.playerX(), area.playerZ(), radius, previous.playerX(), previous.playerZ());
            else ensureSquare(area.playerX(), area.playerZ(), radius);
            extendSquare(area.gridX(), area.gridZ(), radius, area.playerX(), area.playerZ());
        }
        if (area.hasCentre())
            ensureSquare(area.centreX(), area.centreZ(), LoadArea.CENTRE_RADIUS + ChunkPipeline.TERRAIN_RING);
    }

    // ---- Adding and removing columns.

    /** Returns the column at this place, and adds it if it is missing. */
    Column ensure(int x, int z) {
        long key = key(x, z);
        Column column = columns.get(key);
        if (column != null) return column;
        column = new Column(x, z);
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) continue;
                Column neighbour = columns.get(key(x + dx, z + dz));
                if (neighbour == null) continue;
                int i = (dz + 1) * 3 + dx + 1;
                column.neighbours[i] = neighbour;
                neighbour.neighbours[8 - i] = column; // 8 - i is the opposite direction
                if (neighbour.stage >= TERRAIN) column.neighboursWithTerrain++;
                if (neighbour.stage >= DECORATED) column.neighboursDecorated++;
                if (neighbour.neighboursDecorated == 9) column.neighboursFinal++;
            }
        column.distantWrites = writesWithoutColumn.remove(key);
        columns.put(key, column);
        addToList(column);
        return column;
    }

    void ensureSquare(int x, int z, int radius) {
        for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) ensure(x + dx, z + dz);
    }

    /** Pruning never touches the current area. Visit just the exposed strips, in the same order as ensureSquare. */
    private void extendSquare(int x, int z, int radius, int oldX, int oldZ) {
        if (x == oldX && z == oldZ) return;
        for (int dz = -radius; dz <= radius; dz++) {
            int first = -radius, last = radius;
            if (Math.abs(z + dz - oldZ) <= radius) {
                if (x > oldX) first = Math.max(first, oldX - x + radius + 1);
                else last = Math.min(last, oldX - x - radius - 1);
            }
            for (int dx = first; dx <= last; dx++) ensure(x + dx, z + dz);
        }
    }

    void remove(Column column) {
        setStage(column, EMPTY);
        removeFromList(column);
        column.dropped = true;
        for (int i = 0; i < 9; i++)
            if (i != 4 && column.neighbours[i] != null) column.neighbours[i].neighbours[8 - i] = null;
        columns.remove(key(column.x, column.z));
        if (column.distantWrites != null) writesFor(column.x, column.z).addAll(column.distantWrites);
    }

    void clear() {
        columns.clear();
        inProgress.clear();
        candidates.clear();
        empty.clear();
        emptyCount = 0;
        finished.clear();
        noneFinished = true;
        // So that the next ChunkPipeline.follow sees a change and adds the columns again.
        area = LoadArea.NOTHING;
    }

    private List<DistantWrites> writesFor(int x, int z) {
        return writesWithoutColumn.computeIfAbsent(key(x, z), unused -> new ArrayList<>());
    }

    void addWritesWithoutColumn(DistantWrites writes) {
        writesFor(writes.x(), writes.z()).add(writes);
    }

    /** Removes and returns everything written to columns without terrain, whether they are in the graph or not. */
    List<DistantWrites> takeWritesWithoutTerrain() {
        var taken = new ArrayList<DistantWrites>();
        for (var list : writesWithoutColumn.values()) taken.addAll(list);
        writesWithoutColumn.clear();
        for (Column column : columns.values())
            if (column.distantWrites != null && !column.hasTerrain()) {
                taken.addAll(column.distantWrites);
                column.distantWrites = null;
            }
        return taken;
    }

    // ---- Stages and lists.

    void setStage(Column column, int stage) {
        int before = column.stage;
        if (before == stage) return;
        if (before == LIT) {
            finished.remove(column);
            noneFinished = finished.isEmpty();
        }
        column.stage = stage;
        if (before >= TERRAIN != stage >= TERRAIN)
            for (Column neighbour : column.neighbours) {
                if (neighbour == null) continue;
                neighbour.neighboursWithTerrain += stage >= TERRAIN ? 1 : -1;
                if (neighbour.stage == TERRAIN) updateCandidate(neighbour);
            }
        if (before >= DECORATED != stage >= DECORATED) countDecorated(column, stage >= DECORATED ? 1 : -1);
        if (stage < LIT) {
            addToList(column);
            updateCandidate(column);
        } else removeFromList(column);
        if (stage == LIT) {
            noneFinished = false;
            finished.addOrUpdate(column, area.score(column.x, column.z, 0));
        }
    }

    private void countDecorated(Column column, int change) {
        for (Column neighbour : column.neighbours) {
            if (neighbour == null) continue;
            boolean wasFinal = neighbour.neighboursDecorated == 9;
            neighbour.neighboursDecorated += change;
            boolean isFinal = neighbour.neighboursDecorated == 9;
            if (wasFinal == isFinal) continue;
            for (Column twoAway : neighbour.neighbours) {
                if (twoAway == null) continue;
                twoAway.neighboursFinal += isFinal ? 1 : -1;
                if (twoAway.stage == DECORATED) updateCandidate(twoAway);
            }
        }
    }

    /** To be called when blocks in this column have changed, because that makes the light of its neighbours wrong. */
    void undoLightAround(Column column) {
        updateCandidate(column);
        for (Column neighbour : column.neighbours)
            if (neighbour != null && neighbour.stage == LIT) setStage(neighbour, DECORATED);
    }

    private void updateCandidate(Column column) {
        if (column.listIndex < 0) return;
        boolean ready = column.stage == TERRAIN ? column.neighboursWithTerrain == 9 : column.neighboursFinal == 9;
        candidates.set(column.listIndex, ready || column.distantWrites != null);
    }

    private void addToList(Column column) {
        if (column.stage == EMPTY) {
            if (column.listIndex == IN_EMPTY_LIST) return;
            removeFromList(column);
            column.listIndex = IN_EMPTY_LIST;
            empty.addOrUpdate(column, area.score(column.x, column.z, ChunkPipeline.TERRAIN_RING));
            emptyCount++;
            return;
        }
        if (column.listIndex >= 0) return;
        removeFromList(column);
        column.listIndex = inProgress.size();
        inProgress.add(column);
    }

    private void removeFromList(Column column) {
        if (column.listIndex == IN_EMPTY_LIST) {
            column.listIndex = IN_NO_LIST;
            empty.remove(column);
            emptyCount--;
        }
        if (column.listIndex < 0) return;
        // The last one takes its place. That is faster than moving all that come after it.
        Column last = inProgress.remove(inProgress.size() - 1);
        candidates.clear(inProgress.size());
        if (last != column) {
            inProgress.set(column.listIndex, last);
            last.listIndex = column.listIndex;
            updateCandidate(last);
        }
        column.listIndex = IN_NO_LIST;
    }

    // ---- What to do next.

    /** What this column needs next, or null if it has to wait. */
    static ColumnJob nextJob(Column column) {
        if (column.busy || column.stage >= LIT) return null;
        if (column.stage == EMPTY) return ColumnJob.MAKE_TERRAIN;
        if (column.distantWrites != null) return column.readers != 0 ? null : ColumnJob.APPLY_DISTANT_WRITES;
        if (column.stage == TERRAIN) return column.neighboursWithTerrain == 9 ? ColumnJob.DECORATE : null;
        return column.neighboursFinal == 9 ? ColumnJob.SOLVE_LIGHT : null;
    }

    /** Whether no other job or save is using what this job needs. */
    private boolean mayStart(Column column, ColumnJob job) {
        return switch (job) {
            case DECORATE -> neighboursWritable(column) && saves.isSaved(column.neighbours);
            case APPLY_DISTANT_WRITES -> saves.isSaved(column.x, column.z);
            case SOLVE_LIGHT -> neighboursReadable(column);
            default -> true;
        };
    }

    private static boolean neighboursWritable(Column column) {
        for (Column neighbour : column.neighbours)
            if (neighbour.inUse() || neighbour.distantWrites != null) return false;
        return true;
    }

    private static boolean neighboursReadable(Column column) {
        for (Column neighbour : column.neighbours)
            if (neighbour.busy || neighbour.distantWrites != null && neighbour.stage != LIVE) return false;
        return true;
    }

    /** The most urgent job that can start now, or null. */
    Pick pickNearest() {
        Column best = null;
        ColumnJob bestJob = null;
        long bestScore = Long.MAX_VALUE;
        // Keep the list order for ties. Reservations and saves still have to be checked at the time of the pick.
        for (int i = candidates.nextSetBit(0); i >= 0; i = candidates.nextSetBit(i + 1)) {
            Column column = inProgress.get(i);
            ColumnJob job = nextJob(column);
            if (job == null) continue;
            long score = area.score(column.x, column.z, job.ring);
            if (score >= bestScore || !mayStart(column, job)) continue;
            best = column;
            bestJob = job;
            bestScore = score;
        }
        Column next = nearestEmpty();
        if (next != null && next.heapScore < bestScore) return new Pick(next, ColumnJob.MAKE_TERRAIN);
        return best == null ? null : new Pick(best, bestJob);
    }

    /** The most urgent column that has no terrain and that nobody is working on, or null. */
    private Column nearestEmpty() {
        if (empty.isEmpty()) return null;
        empty.ensureOrdered(area, ChunkPipeline.TERRAIN_RING);
        return empty.peek().heapScore == Long.MAX_VALUE ? null : empty.peek();
    }

    /** Reserves the job until ColumnWork advances its stage or releases its neighbours. */
    void reserve(Column column, ColumnJob job) {
        if (job == ColumnJob.MAKE_TERRAIN) empty.remove(column);
        if (job == ColumnJob.DECORATE) for (Column neighbour : column.neighbours) neighbour.busy = true;
        else column.busy = true;
        if (job == ColumnJob.SOLVE_LIGHT) for (Column neighbour : column.neighbours) neighbour.readers++;
    }

    /** A job that helps to finish this column, or null. Tries the column itself, and then ring after ring around it. */
    Pick pickFor(Column target) {
        for (int ring = 0; ring <= ChunkPipeline.TERRAIN_RING; ring++)
            for (int dz = -ring; dz <= ring; dz++) {
                boolean isWholeRow = ring == 0 || Math.abs(dz) == ring;
                int step = isWholeRow ? 1 : 2 * ring; // the other rows only have both ends in this ring
                for (int dx = -ring; dx <= ring; dx += step) {
                    Column column = get(target.x + dx, target.z + dz);
                    if (column == null) continue;
                    ColumnJob job = nextJob(column);
                    if (job == null || ring > job.ring || !mayStart(column, job)) continue;
                    return new Pick(column, job);
                }
            }
        return null;
    }

    // ---- Finished columns.

    /** Whether {@link #takeNearestFinished} would return nothing. Needs no lock. */
    boolean noneFinished() {
        return noneFinished;
    }

    /** Makes the nearest finished column live and returns it, or null if none is wanted. */
    Column takeNearestFinished() {
        finished.ensureOrdered(area, 0);
        if (finished.isEmpty() || finished.peek().heapScore == Long.MAX_VALUE) {
            noneFinished = true;
            return null;
        }
        Column best = finished.peek();
        takeFinished(best);
        return best;
    }

    void takeFinished(Column column) {
        setStage(column, LIVE);
    }
}
