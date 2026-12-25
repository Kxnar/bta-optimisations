package dev.kxnar.bta.lighting;

import dev.kxnar.bta.world.BlockCells;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.Arrays;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Finds out which of the lava around a column stays dark, for {@link ColumnLightSolver}. See {@link UnlitLava} for
 * why there is dark lava at all. A block of it lights up once there is light next to it, and then its whole lake
 * does.
 *
 * The 3x3 columns are kept as rows of 48 blocks along x, with one bit for each block. So a lake is followed 48 blocks
 * at a time.
 */
final class LavaLighting {
    private static final int SIDE = ColumnLightSolver.SIDE, LAYER = ColumnLightSolver.LAYER;

    private final ColumnLightSolver solver;
    /** Up to which height there is lava that did not light up or that might not have, or -1. */
    int unlitLavaHeight = -1;
    /** Lava that is dark, and lava that is lit. Row z of height y is at (y + 1) * SIDE + z. */
    long[] unlitRows, litRows;
    /** Without the empty rows above. */
    private int rowCount;

    /** Blocks of dark lava that no light gets to. */
    private final IntOpenHashSet tried = new IntOpenHashSet();

    LavaLighting(ColumnLightSolver solver) {
        this.solver = solver;
    }

    /** Which lava lights up because of what is next to it. See {@link UnlitLava}. */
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
        // Row y starts at (y+1)*SIDE, so there is an empty one above and below.
        rowCount = (unlitLavaHeight + 2) * SIDE;
        Arrays.fill(unlitRows, 0, rowCount + SIDE, 0);
        Arrays.fill(litRows, 0, rowCount + SIDE, 0);
        int top = -1;
        for (int i = 0; i < 9; i++) {
            byte[] light = UnlitLava.of(chunks[i]);
            // In a live column light may have come since.
            boolean live = chunks[i].isLoaded;
            for (int source : lightSources[i]) {
                int y = source >> 8;
                if (y > unlitLavaHeight + 1) break;
                short[] ids = solver.blocks[(y >> 4) * 9 + i];
                if (ids == null || solver.emissionById[ids[source & 0xfff] & BlockCells.ID_MASK] == 0) continue;
                int row = (y + 1) * SIDE + i / 3 * 16 + (source >> 4 & 15);
                long bit = 1L << i % 3 * 16 + (source & 15);
                if (UnlitLava.isUnlit(light, source) && !(live && UnlitLava.storedLight(chunks[i], source) != 0)) {
                    unlitRows[row] |= bit;
                    top = Math.max(top, y);
                } else litRows[row] |= bit;
            }
        }
        unlitLavaHeight = top;
        if (top < 0) return;
        lightUp(top);
    }

    /** From {@link #unlitRows} to {@link #litRows}, up to this height. */
    void lightUp(int top) {
        rowCount = (top + 2) * SIDE;
        spreadWithinLakes();
        // What is left has no lit lava beside it. Light may still get there through the air.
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
            for (int pass = 0; pass < 2; pass++)
                for (int k = SIDE; k < rowCount; k++) {
                    int row = pass == 0 ? k : rowCount + SIDE - 1 - k, z = row % SIDE;
                    long left = unlitRows[row];
                    if (left == 0) continue;
                    long lit = litRows[row],
                            by =
                                    lit << 1
                                            | lit >>> 1
                                            | litRows[row - SIDE]
                                            | litRows[row + SIDE]
                                            | (z > 0 ? litRows[row - 1] : 0)
                                            | (z < SIDE - 1 ? litRows[row + 1] : 0);
                    long more = by & left;
                    if (more == 0) continue;
                    while (true) {
                        left &= ~more;
                        lit |= more;
                        more = (lit << 1 | lit >>> 1) & left;
                        if (more == 0) break;
                    }
                    unlitRows[row] = left;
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
     * Goes from there against the light: {@code level} is what a block has to have
     * at least, so that some of it is left at the lake.
     */
    private boolean getsLight(int start) {
        Arrays.fill(solver.queueSizes, 0);
        int count = 0;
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
                int needBefore = needed + solver.lossById[id];
                if (needBefore > 15) continue;
                for (int direction = 0; direction < 6; direction++) {
                    int next = ColumnLightSolver.neighbour(cell, direction);
                    if (next < 0 || solver.level[next] != 0 && solver.level[next] <= needBefore) continue;
                    solver.push(next, needBefore);
                }
                list = solver.queues[needed];
            }
        }
        solver.clear();
        return found;
    }

    /** Whether this block, by its index in the solver, is lava that stays dark. */
    boolean staysDark(int cell) {
        return unlitLavaHeight >= 0 && isSet(unlitRows, cell);
    }
}
