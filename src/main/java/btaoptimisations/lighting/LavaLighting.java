package btaoptimisations.lighting;

import btaoptimisations.world.BlockCells;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.Arrays;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Finds out which of the lava around a column stays dark, for {@link ColumnLightSolver}. {@link UnlitLava} says why there is
 * dark lava at all. Once light gets next to one block of it, the whole lake lights up.
 *
 * <p>The 3 x 3 columns are kept as rows of 48 blocks along x. A row is a long with bit x for the block at x, so one
 * operation handles 48 blocks: {@code row << 1} are their eastern neighbours and {@code row >>> 1} the western ones.
 */
final class LavaLighting {
    private static final int SIDE = ColumnLightSolver.SIDE, LAYER = ColumnLightSolver.LAYER;

    private final ColumnLightSolver solver;
    /** The height of the highest dark lava, or -1. */
    int unlitLavaHeight = -1;
    /**
     * Lava that is dark, and lava that is lit. The row at y and z has the index {@code (y + 1) * SIDE + z}. The first and
     * last layer always stay empty, so that rows at the bottom and top need no special case.
     */
    long[] unlitRows, litRows;
    /** Including the empty layer below, but not the one above. */
    private int rowCount;

    /** Dark lava that {@link #getsLight} has already looked at. */
    private final IntOpenHashSet tried = new IntOpenHashSet();

    LavaLighting(ColumnLightSolver solver) {
        this.solver = solver;
    }

    void findUnlitLava(Chunk[] chunks, int[][] lightSources) {
        unlitLavaHeight = -1;
        for (int i = 0; i < 9; i++)
            if (UnlitLava.of(chunks[i]) != null)
                unlitLavaHeight = Math.max(unlitLavaHeight, (UnlitLava.of(chunks[i]).length >> 8) - 1);
        if (unlitLavaHeight < 0) return;
        if (unlitRows == null) {
            unlitRows = new long[(256 + 2) * SIDE];
            litRows = new long[(256 + 2) * SIDE];
        }
        rowCount = (unlitLavaHeight + 2) * SIDE;
        Arrays.fill(unlitRows, 0, rowCount + SIDE, 0);
        Arrays.fill(litRows, 0, rowCount + SIDE, 0);
        int top = -1;
        for (int i = 0; i < 9; i++) {
            byte[] light = UnlitLava.of(chunks[i]);
            // Lava in a loaded column may have been lit since.
            boolean isLive = chunks[i].isLoaded;
            for (int source : lightSources[i]) {
                int y = source >> 8;
                if (y > unlitLavaHeight + 1) break;
                short[] ids = solver.blocks[(y >> 4) * 9 + i];
                if (ids == null || solver.emissionById[ids[source & 0xfff] & BlockCells.ID_MASK] == 0) continue;
                int row = (y + 1) * SIDE + i / 3 * 16 + (source >> 4 & 15);
                long bit = 1L << i % 3 * 16 + (source & 15);
                if (UnlitLava.isUnlit(light, source) && !(isLive && UnlitLava.storedLight(chunks[i], source) != 0)) {
                    unlitRows[row] |= bit;
                    top = Math.max(top, y);
                } else litRows[row] |= bit;
            }
        }
        unlitLavaHeight = top;
        if (top < 0) return;
        lightUp(top);
    }

    /**
     * Moves all lava that light gets to from {@link #unlitRows} to {@link #litRows}.
     *
     * @param top the height of the highest dark lava
     */
    void lightUp(int top) {
        rowCount = (top + 2) * SIDE;
        spreadWithinLakes();
        // The rest has no lit lava beside it, but light may still get there through the air.
        for (boolean again = true; again; ) {
            again = false;
            for (int row = SIDE; row < rowCount; row++)
                for (long rest = unlitRows[row]; rest != 0; ) {
                    int x = Long.numberOfTrailingZeros(rest);
                    rest &= rest - 1;
                    if ((unlitRows[row] >>> x & 1) == 0 || tried.contains((row - SIDE) * SIDE + x)) continue;
                    if (getsLight((row - SIDE) * SIDE + x)) {
                        unlitRows[row] &= ~(1L << x);
                        litRows[row] |= 1L << x;
                        spreadWithinLakes();
                        again = true;
                    }
                }
            tried.clear();
        }
        tried.clear();
    }

    /** Lets every lake with a lit block light up as a whole. */
    private void spreadWithinLakes() {
        for (boolean again = true; again; ) {
            again = false;
            // Once from the lowest row to the highest and once back, which gets through most lakes in one go.
            for (int pass = 0; pass < 2; pass++)
                for (int k = SIDE; k < rowCount; k++) {
                    boolean isUpwards = pass == 0;
                    int row = isUpwards ? k : rowCount + SIDE - 1 - k, z = row % SIDE;
                    long dark = unlitRows[row];
                    if (dark == 0) continue;
                    long lit = litRows[row],
                            nextToLit =
                                    lit << 1
                                            | lit >>> 1
                                            | litRows[row - SIDE]
                                            | litRows[row + SIDE]
                                            | (z > 0 ? litRows[row - 1] : 0)
                                            | (z < SIDE - 1 ? litRows[row + 1] : 0);
                    long more = nextToLit & dark;
                    if (more == 0) continue;
                    while (true) {
                        dark &= ~more;
                        lit |= more;
                        more = (lit << 1 | lit >>> 1) & dark;
                        if (more == 0) break;
                    }
                    unlitRows[row] = dark;
                    litRows[row] = lit;
                    again = true;
                }
        }
    }

    private boolean isSet(long[] bits, int cell) {
        int row = cell / SIDE + SIDE;
        return row < rowCount + SIDE && (bits[row] >>> cell % SIDE & 1) != 0;
    }

    /**
     * Whether any light arrives next to the dark lake that this block belongs to.
     *
     * <p>This goes backwards, from the lake towards possible sources. It borrows the solver's levels, but here they mean how
     * bright a block would have to be for a level of 1 to be left at the lake. If a source is that bright, the lake lights
     * up.
     */
    private boolean getsLight(int start) {
        Arrays.fill(solver.queueSizes, 0);
        int count = 0;
        // Level 0 has no use for its queue.
        int[] lake = solver.queues[0];
        lake[count++] = start;
        tried.add(start);
        boolean found = false;
        for (int i = 0; i < count; i++) {
            int cell = lake[i];
            for (int direction = 0; direction < 6; direction++) {
                int next = ColumnLightSolver.neighbour(cell, direction);
                if (next < 0) continue;
                if (isSet(unlitRows, next)) {
                    if (!tried.add(next)) continue;
                    if (count == lake.length) solver.queues[0] = lake = Arrays.copyOf(lake, count * 2);
                    lake[count++] = next;
                } else if (solver.level[next] == 0) solver.push(next, 1);
            }
        }
        search:
        for (int needed = 1; needed <= 15; needed++) {
            int[] list = solver.queues[needed];
            for (int i = 0; i < solver.queueSizes[needed]; i++) {
                int cell = list[i];
                if (solver.level[cell] != needed) continue;
                int id = solver.id(cell);
                if (solver.emissionById[id] >= needed && !isSet(unlitRows, cell)) {
                    found = true;
                    break search;
                }
                int neededBefore = needed + solver.lossById[id];
                if (neededBefore > 15) continue;
                for (int direction = 0; direction < 6; direction++) {
                    int next = ColumnLightSolver.neighbour(cell, direction);
                    if (next < 0 || solver.level[next] != 0 && solver.level[next] <= neededBefore) continue;
                    solver.push(next, neededBefore);
                }
                list = solver.queues[needed];
            }
        }
        solver.clear();
        return found;
    }

    /** @param cell as in {@link ColumnLightSolver} */
    boolean staysDark(int cell) {
        return unlitLavaHeight >= 0 && isSet(unlitRows, cell);
    }
}
