package btaoptimisations.worldgen;

import btaoptimisations.lighting.UnlitLava;
import btaoptimisations.world.ChunkHooks;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.List;
import net.minecraft.core.world.chunk.Chunk;

/**
 * One column of the world, from when the {@link ChunkPipeline} begins with it until it is dropped from memory. Hold the
 * lock of the pipeline to use anything but {@link #x} and {@link #z}. Only a job may use the chunks of the columns that it
 * has reserved without the lock.
 */
public final class Column {
    // The stages, in order. Code compares them with < and >=.

    static final int EMPTY = 0;
    /** Has terrain, either generated or read from the save. */
    static final int TERRAIN = 1;
    /** Has trees, ores and structures as well. */
    static final int DECORATED = 2;
    /** Has its light, and waits for the game thread to take it. */
    static final int LIT = 3;
    /** Part of the world. Belongs to the game thread, and no worker writes to it. */
    static final int LIVE = 4;

    // Values of listIndex that are not a position.
    static final int IN_NO_LIST = -1;
    static final int IN_EMPTY_LIST = -2;

    public final int x, z;
    /** The 3x3 around this column, row by row, with this column at index 4. Null where there is none. */
    final Column[] neighbours = new Column[9];

    public Chunk chunk;
    int stage;

    /** How many of the nine {@link #neighbours} have terrain, and how many are decorated. */
    int neighboursWithTerrain, neighboursDecorated;
    /**
     * How many of the nine are final, which means that all of their own neighbours are decorated. Nothing can write to such
     * a column any more, except {@link DistantWrites}.
     */
    int neighboursFinal;

    /** A job is writing to this column, or the game thread has not let go of it yet. */
    boolean busy;
    /** How many jobs are reading this column. */
    int readers;
    /** No longer in the {@link ColumnGraph}. */
    boolean dropped;

    /** The position in the list of columns in progress of the {@link ColumnGraph}, or one of the constants above. */
    int listIndex = IN_NO_LIST;

    boolean inFinishedList;
    /** The order in which empty columns get terrain, see {@link LoadArea#score}. Lower comes first. */
    long priority;

    /** See {@link btaoptimisations.lighting.ColumnLightSolver#findLightSources}. Null if unknown. */
    int[] lightSources;
    /** {@link ChunkHooks#btaopt$edits} of the chunk when {@link #lightSources} were found. */
    int lightSourcesEditCount;
    /** {@link ChunkHooks#btaopt$edits} of the {@link #neighbours} when this column was lit. */
    final int[] editCountsWhenLit = new int[9];
    /** Highest block around that had dark lava next to it when this column was lit, or -1. See {@link UnlitLava}. */
    int unlitLavaHeight = -1;

    /** Blocks that structures further away have placed here and that are not in the chunk yet, or null. */
    List<DistantWrites> distantWrites;
    /**
     * The ticks that the decorator scheduled, four numbers for each: x, y, z, and the block id in the lowest
     * {@link btaoptimisations.world.BlockCells#ID_BITS} bits with the delay above it.
     */
    IntArrayList scheduledTicks;

    Column(int x, int z) {
        this.x = x;
        this.z = z;
        neighbours[4] = this;
    }

    public Chunk chunk() {
        return chunk;
    }

    /** Up to which height the sides need {@link btaoptimisations.lighting.LiveLightingEngine#joinColumns}, or -1. */
    public int unlitLavaHeight() {
        return unlitLavaHeight;
    }

    boolean hasTerrain() {
        return stage >= TERRAIN;
    }

    /** Whether a job reads or writes this column, or the game thread has it. */
    boolean inUse() {
        return busy || readers != 0 || stage == LIVE;
    }

    @Override
    public String toString() {
        return "Column " + x + "," + z + " stage=" + stage + " terrain=" + neighboursWithTerrain + "/9 decorated="
                + neighboursDecorated + "/9 final=" + neighboursFinal + "/9 readers=" + readers
                + (busy ? " busy" : "") + (distantWrites != null ? " distantWrites" : "")
                + (dropped ? " dropped" : "");
    }
}
