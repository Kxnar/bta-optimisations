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
import java.util.Collection;
import java.util.List;

/**
 * All columns of a {@link ChunkPipeline}, how far each has come, and which job is next.
 *
 * Each column counts how many of its neighbours have reached a stage, so that nobody has to look
 * around to see whether a job can start. {@link #setStage} keeps those counts and the lists right.
 *
 * Nothing here takes a lock. Callers hold the one of the pipeline.
 */
final class ColumnGraph {
    /** A picked job and its column. */
    record Pick(Column column, ColumnJob job) {}

    private final SaveBacklog saves;
    private final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>(8192);
    private LoadArea area = LoadArea.NOTHING;

    /** Columns with terrain but without light. */
    private final ArrayList<Column> inProgress = new ArrayList<>();
    /**
     * Columns without terrain, nearest last once {@link #emptySorted}. Most of a new view is in
     * here, and going through all of it for each job kept the lock from everybody else.
     * Entries that got their terrain or were dropped stay until they come up.
     */
    private final ArrayList<Column> empty = new ArrayList<>();

    private boolean emptySorted;
    /** Without the entries of {@link #empty} that are out of date. */
    private int emptyCount;

    /** Columns with light. Some may have lost it since, see {@link Column#inFinishedList}. */
    private final ArrayList<Column> finished = new ArrayList<>();
    /**
     * Nothing in {@link #finished} is wanted. Read without the lock: until this changes the game thread
     * need not ask for it.
     */
    private volatile boolean noneFinished;

    /** Writes to columns that are not in the graph. */
    private final Long2ObjectOpenHashMap<List<DistantWrites>> writesWithoutColumn = new Long2ObjectOpenHashMap<>();

    ColumnGraph(SaveBacklog saves) {
        this.saves = saves;
    }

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
        this.area = area;
        emptySorted = noneFinished = false;
    }

    // ---- Adding and removing columns.

    /** The column at this place, which is added if it is missing. */
    Column ensure(int x, int z) {
        long key = key(x, z);
        Column column = columns.get(key);
        if (column != null) return column;
        column = new Column(x, z);
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++) {
                if ((dx | dz) == 0) continue;
                Column neighbour = columns.get(key(x + dx, z + dz));
                if (neighbour == null) continue;
                int i = (dz + 1) * 3 + dx + 1;
                column.neighbours[i] = neighbour;
                neighbour.neighbours[8 - i] = column;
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
        empty.clear();
        emptyCount = 0;
        finished.clear();
        // The next call of ChunkPipeline.follow starts over.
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
        column.stage = stage;
        if (before >= TERRAIN != stage >= TERRAIN)
            for (Column neighbour : column.neighbours)
                if (neighbour != null) neighbour.neighboursWithTerrain += stage >= TERRAIN ? 1 : -1;
        if (before >= DECORATED != stage >= DECORATED) countDecorated(column, stage >= DECORATED ? 1 : -1);
        if (stage < LIT) addToList(column);
        else removeFromList(column);
        if (stage == LIT) {
            noneFinished = false;
            if (!column.inFinishedList) {
                column.inFinishedList = true;
                finished.add(column);
            }
        }
    }

    private static void countDecorated(Column column, int change) {
        for (Column neighbour : column.neighbours) {
            if (neighbour == null) continue;
            boolean finalBefore = neighbour.neighboursDecorated == 9;
            neighbour.neighboursDecorated += change;
            boolean finalNow = neighbour.neighboursDecorated == 9;
            if (finalBefore == finalNow) continue;
            for (Column second : neighbour.neighbours) if (second != null) second.neighboursFinal += finalNow ? 1 : -1;
        }
    }

    /** What was written near a finished column makes its light wrong. */
    void undoLightAround(Column column) {
        for (Column neighbour : column.neighbours)
            if (neighbour != null && neighbour.stage == LIT) setStage(neighbour, DECORATED);
    }

    private void addToList(Column column) {
        if (column.stage == EMPTY) {
            if (column.listIndex == IN_EMPTY_LIST) return;
            removeFromList(column);
            column.listIndex = IN_EMPTY_LIST;
            empty.add(column);
            emptyCount++;
            emptySorted = false;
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
            emptyCount--;
        }
        if (column.listIndex < 0) return;
        Column last = inProgress.remove(inProgress.size() - 1);
        if (last != column) {
            inProgress.set(column.listIndex, last);
            last.listIndex = column.listIndex;
        }
        column.listIndex = IN_NO_LIST;
    }

    // ---- What to do next.

    /** What this column needs next if nothing else holds it, or null. */
    private static ColumnJob nextJob(Column column) {
        if (column.busy || column.stage >= LIT) return null;
        if (column.stage == EMPTY) return ColumnJob.MAKE_TERRAIN;
        if (column.distantWrites != null) return column.readers != 0 ? null : ColumnJob.APPLY_DISTANT_WRITES;
        if (column.stage == TERRAIN) return column.neighboursWithTerrain == 9 ? ColumnJob.DECORATE : null;
        return column.neighboursFinal == 9 ? ColumnJob.SOLVE_LIGHT : null;
    }

    /** Whether the columns around this one allow the job. */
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

    /** The job that brings the nearest unfinished column closer to being finished, or null. */
    Pick pickNearest() {
        Column best = null;
        ColumnJob bestJob = null;
        long bestScore = Long.MAX_VALUE;
        for (int i = 0, count = inProgress.size(); i < count; i++) {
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
        if (next != null && next.priority < bestScore) return new Pick(next, ColumnJob.MAKE_TERRAIN);
        return best == null ? null : new Pick(best, bestJob);
    }

    /** The nearest column that nobody has begun with. */
    private Column nearestEmpty() {
        if (!emptySorted) {
            emptySorted = true;
            empty.removeIf(column -> column.listIndex != IN_EMPTY_LIST || column.dropped);
            for (Column column : empty) column.priority = area.score(column.x, column.z, ChunkPipeline.TERRAIN_RING);
            empty.sort((a, b) -> Long.compare(b.priority, a.priority));
        }
        for (int i = empty.size() - 1; i >= 0; i--) {
            Column column = empty.get(i);
            if (column.listIndex != IN_EMPTY_LIST || column.dropped) {
                if (i == empty.size() - 1) empty.remove(i);
                continue;
            }
            if (column.busy) continue;
            return column.priority == Long.MAX_VALUE ? null : column;
        }
        return null;
    }

    /** A job that this column depends on, the nearest first, or null. */
    Pick pickFor(Column target) {
        for (int ring = 0; ring <= ChunkPipeline.TERRAIN_RING; ring++)
            for (int dz = -ring; dz <= ring; dz++)
                // Whole rows at the top and bottom of the ring, and only both ends of the others.
                for (int dx = -ring; dx <= ring; dx += Math.abs(dz) == ring || ring == 0 ? 1 : 2 * ring) {
                    Column column = get(target.x + dx, target.z + dz);
                    if (column == null) continue;
                    ColumnJob job = nextJob(column);
                    if (job == null || ring > job.ring || !mayStart(column, job)) continue;
                    return new Pick(column, job);
                }
        return null;
    }

    // ---- Finished columns.

    /** Whether {@link #takeNearestFinished} would return nothing. The only thing here that needs no lock. */
    boolean noneFinished() {
        return noneFinished;
    }

    /** Makes the nearest finished column live and returns it, or null if none is wanted. */
    Column takeNearestFinished() {
        Column best = null;
        int bestIndex = -1;
        long bestScore = Long.MAX_VALUE;
        for (int i = finished.size() - 1; i >= 0; i--) {
            Column column = finished.get(i);
            if (column.stage != LIT) {
                column.inFinishedList = false;
                // The last one takes its place, and that may be the best so far.
                removeFinished(i);
                if (bestIndex == finished.size()) bestIndex = i;
                continue;
            }
            long score = area.score(column.x, column.z, 0);
            if (score < bestScore) {
                bestScore = score;
                best = column;
                bestIndex = i;
            }
        }
        if (best == null) {
            noneFinished = true;
            return null;
        }
        best.inFinishedList = false;
        removeFinished(bestIndex);
        setStage(best, LIVE);
        return best;
    }

    private void removeFinished(int index) {
        Column last = finished.remove(finished.size() - 1);
        if (index < finished.size()) finished.set(index, last);
    }

    void takeFinished(Column column) {
        column.inFinishedList = false;
        finished.remove(column);
        setStage(column, LIVE);
    }

    /** Takes columns off the list that are not finished any more. */
    void tidyFinished() {
        finished.removeIf(column -> {
            if (column.stage == LIT) return false;
            column.inFinishedList = false;
            return true;
        });
    }
}
