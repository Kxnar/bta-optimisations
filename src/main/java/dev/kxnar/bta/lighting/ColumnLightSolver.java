package dev.kxnar.bta.lighting;

import dev.kxnar.bta.world.ChunkMemoryPool;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Converged sky and block light for one column.
 *
 * Light loses at least one level per block, so the centre column depends on at
 * most 14 blocks of each neighbour. The solver floods that area by descending
 * level, which settles each cell once, and drops everything that is too far
 * away to reach the centre. The result is the fixed point that BTA's queued
 * updates approach: max(emission, brightest neighbour - max(1, opacity)).
 */
public final class ColumnLightSolver {
    private static final int SIDE = 48, LAYER = SIDE * SIDE;
    private static final int[] STEP = {-1, 1, -SIDE, SIDE, -LAYER, LAYER};

    /** Loss when light enters a block, at least 1 and at most 15. */
    private byte[] loss;

    private byte[] glow;
    private final byte[] level = new byte[LAYER * 256];
    /** Everything in {@link #level} outside these cells is zero. */
    private int lowest = Integer.MAX_VALUE, highest = -1;

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final VarHandle EIGHT = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());
    private final int[] height = new int[LAYER];
    /** Distance in blocks from the centre column. */
    private static final byte[] AWAY = new byte[LAYER];

    private final short[][] blocks = new short[16 * 9][];
    private int[][] queue = new int[16][4096];
    private final int[] size = new int[16];

    static {
        for (int z = 0; z < SIDE; z++)
            for (int x = 0; x < SIDE; x++)
                AWAY[z * SIDE + x] =
                        (byte) (Math.max(0, Math.max(16 - x, x - 31)) + Math.max(0, Math.max(16 - z, z - 31)));
    }

    private void tables() {
        int[] opacity = Blocks.lightBlock, emission = Blocks.lightEmission;
        loss = new byte[0x4000];
        glow = new byte[0x4000];
        for (int id = 0; id < 0x4000 && id < opacity.length; id++) {
            loss[id] = (byte) Math.max(1, Math.min(15, opacity[id]));
            glow[id] = (byte) Math.max(0, Math.min(15, emission[id]));
        }
    }

    /** Blocks that emit light, packed as y<<8 | z<<4 | x. */
    public static int[] lamps(Chunk chunk) {
        int[] emission = Blocks.lightEmission;
        int[] found = new int[64];
        int n = 0;
        for (int i = 0; i < 16; i++) {
            short[] ids = chunk.getSection(i).blocks;
            if (ids == null) continue;
            for (int k = 0; k < 4096; k++) {
                int id = ids[k];
                if (id == 0 || emission[id & 0x3fff] == 0) continue;
                if (n == found.length) found = Arrays.copyOf(found, n * 2);
                found[n++] = i << 12 | k;
            }
        }
        return n == found.length ? found : Arrays.copyOf(found, n);
    }

    private int id(int cell) {
        int y = cell / LAYER, rest = cell - y * LAYER, z = rest / SIDE, x = rest - z * SIDE;
        short[] ids = blocks[(y >> 4) * 9 + (z >> 4) * 3 + (x >> 4)];
        return ids == null ? 0 : ids[(y & 15) << 8 | (z & 15) << 4 | x & 15] & 0x3fff;
    }

    private void push(int cell, int value) {
        level[cell] = (byte) value;
        if (cell < lowest) lowest = cell;
        if (cell > highest) highest = cell;
        int n = size[value];
        int[] list = queue[value];
        if (n == list.length) queue[value] = list = Arrays.copyOf(list, n * 2);
        list[n] = cell;
        size[value] = n + 1;
    }

    /** Whether a section may have a level other than zero. */
    private boolean touched(int section) {
        return highest >= section * 16 * LAYER && lowest < (section + 1) * 16 * LAYER;
    }

    /** The whole array does not fit in the cache of a core, and light seldom gets far from the surface. */
    private void clear() {
        if (highest >= 0) Arrays.fill(level, lowest, highest + 1, (byte) 0);
        lowest = Integer.MAX_VALUE;
        highest = -1;
        if (AUDIT)
            for (byte value : level) if (value != 0) throw new AssertionError("light left over from another column");
    }

    /**
     * @param near the 3x3 around the column in z*3+x order
     * @param lamps the emitting blocks of each
     * @return one page of packed light per section, sky in the high half. A
     *         null page is unlit. Uniform full sunlight uses the given page.
     */
    public byte[][] solve(Chunk[] near, int[][] lamps, boolean sky, byte[] sun) {
        if (loss == null) tables();
        for (int i = 0; i < 9; i++) {
            var sections = near[i];
            for (int y = 0; y < 16; y++) blocks[y * 9 + i] = sections.getSection(y).blocks;
        }
        byte[][] pages = new byte[16][];
        if (sky) {
            daylight(near);
            for (int s = 0; s < 16; s++) pages[s] = skyPage(s, sun);
            clear();
        }
        if (glows(near, lamps)) {
            for (int s = 0; s < 16; s++) if (touched(s)) addBlockLight(pages, s, sun);
            clear();
        }
        Arrays.fill(blocks, null);
        return pages;
    }

    private void daylight(Chunk[] near) {
        int[] height = this.height;
        for (int cz = 0; cz < 3; cz++)
            for (int cx = 0; cx < 3; cx++) {
                short[] map = near[cz * 3 + cx].heightMap;
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) height[(cz * 16 + z) * SIDE + cx * 16 + x] = map[z << 4 | x];
            }
        Arrays.fill(size, 0);
        byte[] loss = this.loss, level = this.level;
        for (int z = 2; z < SIDE - 2; z++)
            for (int x = 2; x < SIDE - 2; x++) {
                int column = z * SIDE + x, away = AWAY[column];
                if (away > 13) continue;
                int top = height[column];
                if (top <= 0) continue;
                int from = Math.min(
                        Math.min(height[column - 1], height[column + 1]),
                        Math.min(height[column - SIDE], height[column + SIDE]));
                if (from >= top) from = top - 1;
                if (from < 0) from = 0;
                for (int y = top - 1; y >= from; y--) {
                    int cell = y * LAYER + column, value = 15 - loss[id(cell)];
                    if (value > away) push(cell, value);
                }
                // An update at the very bottom would also find open sky below the world. BTA
                // makes none for a new column, so the underside of floating islands is dark.
            }
        spread(true);
    }

    /** Up to which height the last column had dark lava around it that did or did not light up, or -1. */
    public int dark = -1;
    // One bit per block of a row along x, in rows of z and y.
    private long[] cold, hot;
    private int rows;

    /** Which lava lights up because of what is next to it. See {@link UnlitLava}. */
    private void wake(Chunk[] near, int[][] lamps) {
        dark = -1;
        for (int i = 0; i < 9; i++)
            if (UnlitLava.of(near[i]) != null) dark = Math.max(dark, (UnlitLava.of(near[i]).length >> 8) - 1);
        if (dark < 0) return;
        if (cold == null) {
            cold = new long[(256 + 2) * SIDE];
            hot = new long[(256 + 2) * SIDE];
        }
        // Row y starts at (y+1)*SIDE, so there is an empty one above and below.
        rows = (dark + 2) * SIDE;
        Arrays.fill(cold, 0, rows + SIDE, 0);
        Arrays.fill(hot, 0, rows + SIDE, 0);
        int top = -1;
        for (int i = 0; i < 9; i++) {
            byte[] light = UnlitLava.of(near[i]);
            // In a live column light may have come since.
            boolean live = near[i].isLoaded;
            for (int lamp : lamps[i]) {
                int y = lamp >> 8;
                if (y > dark + 1) break;
                short[] ids = blocks[(y >> 4) * 9 + i];
                if (ids == null || glow[ids[lamp & 0xfff] & 0x3fff] == 0) continue;
                int row = (y + 1) * SIDE + i / 3 * 16 + (lamp >> 4 & 15);
                long bit = 1L << i % 3 * 16 + (lamp & 15);
                if (UnlitLava.dark(light, lamp) && !(live && UnlitLava.stored(near[i], lamp) != 0)) {
                    cold[row] |= bit;
                    top = Math.max(top, y);
                } else hot[row] |= bit;
            }
        }
        dark = top;
        if (top < 0) return;
        kindle(top);
    }

    /** From {@link #cold} to {@link #hot}, up to this height. */
    private void kindle(int top) {
        rows = (top + 2) * SIDE;
        join();
        // What is left has no lit lava beside it. Light may still get there through the air.
        for (boolean again = true; again; ) {
            again = false;
            for (int row = SIDE; row < rows; row++)
                for (long rest = cold[row]; rest != 0; ) {
                    int x = Long.numberOfTrailingZeros(rest);
                    rest &= rest - 1;
                    if ((cold[row] >>> x & 1) == 0 || tried.contains((row - SIDE) * SIDE + x)) continue;
                    if (reached((row - SIDE) * SIDE + x)) {
                        cold[row] &= ~(1L << x);
                        hot[row] |= 1L << x;
                        join();
                        again = true;
                    }
                }
            tried.clear();
        }
        tried.clear();
    }

    private final IntOpenHashSet tried = new IntOpenHashSet();

    /** Lets every lake with a lit block light up as a whole. */
    private void join() {
        for (boolean again = true; again; ) {
            again = false;
            for (int pass = 0; pass < 2; pass++)
                for (int k = SIDE; k < rows; k++) {
                    int row = pass == 0 ? k : rows + SIDE - 1 - k, z = row % SIDE;
                    long left = cold[row];
                    if (left == 0) continue;
                    long lit = hot[row],
                            by =
                                    lit << 1
                                            | lit >>> 1
                                            | hot[row - SIDE]
                                            | hot[row + SIDE]
                                            | (z > 0 ? hot[row - 1] : 0)
                                            | (z < SIDE - 1 ? hot[row + 1] : 0);
                    long more = by & left;
                    if (more == 0) continue;
                    while (true) {
                        left &= ~more;
                        lit |= more;
                        more = (lit << 1 | lit >>> 1) & left;
                        if (more == 0) break;
                    }
                    cold[row] = left;
                    hot[row] = lit;
                    again = true;
                }
        }
    }

    private boolean row(long[] bits, int cell) {
        int row = cell / SIDE + SIDE;
        return row < rows + SIDE && (bits[row] >>> cell % SIDE & 1) != 0;
    }

    /**
     * Whether any light arrives next to the dark lake that this block belongs to.
     * Goes from there against the light: {@code level} is what a block has to have
     * at least, so that some of it is left at the lake.
     */
    private boolean reached(int start) {
        Arrays.fill(size, 0);
        int n = 0;
        int[] lake = queue[0];
        lake[n++] = start;
        tried.add(start);
        boolean found = false;
        for (int k = 0; k < n; k++) {
            int cell = lake[k];
            for (int d = 0; d < 6; d++) {
                int next = beside(cell, d);
                if (next < 0) continue;
                if (row(cold, next)) {
                    if (!tried.add(next)) continue;
                    if (n == lake.length) queue[0] = lake = Arrays.copyOf(lake, n * 2);
                    lake[n++] = next;
                } else if (level[next] == 0) push(next, 1);
            }
        }
        search:
        for (int need = 1; need <= 15; need++) {
            int[] list = queue[need];
            for (int k = 0; k < size[need]; k++) {
                int cell = list[k];
                if (level[cell] != need) continue;
                int id = id(cell);
                if (glow[id] >= need && !row(cold, cell)) {
                    found = true;
                    break search;
                }
                int before = need + loss[id];
                if (before > 15) continue;
                for (int d = 0; d < 6; d++) {
                    int next = beside(cell, d);
                    if (next < 0 || level[next] != 0 && level[next] <= before) continue;
                    push(next, before);
                }
                list = queue[need];
            }
        }
        clear();
        return found;
    }

    private static int beside(int cell, int d) {
        int x = cell % SIDE, z = cell / SIDE % SIDE, y = cell / LAYER;
        if (d == 0
                ? x == 0
                : d == 1 ? x == SIDE - 1 : d == 2 ? z == 0 : d == 3 ? z == SIDE - 1 : d == 4 ? y == 0 : y == 255)
            return -1;
        return cell + STEP[d];
    }

    private boolean glows(Chunk[] near, int[][] lamps) {
        wake(near, lamps);
        Arrays.fill(size, 0);
        boolean any = false;
        for (int i = 0; i < 9; i++) {
            int ox = i % 3 * 16, oz = i / 3 * 16;
            Chunk chunk = near[i];
            for (int lamp : lamps[i]) {
                int y = lamp >> 8, z = oz + (lamp >> 4 & 15), x = ox + (lamp & 15), column = z * SIDE + x;
                short[] ids = blocks[(y >> 4) * 9 + i];
                // A live neighbour may have changed since its list was made.
                int value = ids == null ? 0 : glow[ids[lamp & 0xfff] & 0x3fff];
                if (value <= AWAY[column]) continue;
                int cell = y * LAYER + column;
                if (level[cell] >= value || dark >= 0 && row(cold, cell)) continue;
                push(cell, value);
                any = true;
            }
        }
        if (any) spread(false);
        return any;
    }

    private void spread(boolean sky) {
        byte[] level = this.level, loss = this.loss;
        int[] height = this.height;
        for (int bright = 15; bright > 1; bright--) {
            int n = size[bright];
            int[] list = queue[bright];
            // Nothing pushes into its own bucket, since every step loses light.
            for (int k = 0; k < n; k++) {
                int cell = list[k];
                if (level[cell] != bright) continue;
                int y = cell / LAYER, column = cell - y * LAYER;
                int x = column % SIDE;
                for (int d = 0; d < 6; d++) {
                    if (d < 2) {
                        if (d == 0 ? x == 0 : x == SIDE - 1) continue;
                    } else if (d < 4) {
                        if (d == 2 ? column < SIDE : column >= LAYER - SIDE) continue;
                    } else if (d == 4 ? y == 0 : y == 255) continue;
                    int next = cell + STEP[d];
                    int below = level[next];
                    if (below >= bright - 1) continue;
                    int beside = d < 4 ? column + STEP[d] : column;
                    int ny = d < 4 ? y : d == 4 ? y - 1 : y + 1;
                    if (sky && ny >= height[beside]) continue;
                    int bx = d == 0 ? x - 1 : d == 1 ? x + 1 : x, bz = (beside - bx) / SIDE;
                    short[] ids = blocks[(ny >> 4) * 9 + (bz >> 4) * 3 + (bx >> 4)];
                    int value =
                            bright - (ids == null ? 1 : loss[ids[(ny & 15) << 8 | (bz & 15) << 4 | bx & 15] & 0x3fff]);
                    if (value <= below || value <= AWAY[beside]) continue;
                    push(next, value);
                }
            }
        }
    }

    private byte[] skyPage(int section, byte[] sun) {
        int base = section * 16;
        int lowest = 255, highest = 0;
        for (int z = 16; z < 32; z++)
            for (int x = 16; x < 32; x++) {
                int h = height[z * SIDE + x];
                if (h < lowest) lowest = h;
                if (h > highest) highest = h;
            }
        if (highest <= base && sun != null) return sun;
        if (lowest >= base + 16 && !touched(section)) return null;
        byte[] page = ChunkMemoryPool.page(false);
        int any = 0;
        for (int y = 0; y < 16; y++) {
            int wy = base + y;
            for (int z = 0; z < 16; z++) {
                int column = (z + 16) * SIDE + 16, out = y << 8 | z << 4, cell = wy * LAYER + column;
                for (int x = 0; x < 16; x++) {
                    int value = wy >= height[column + x] ? 15 : level[cell + x];
                    any |= value;
                    page[out | x] = (byte) (value << 4);
                }
            }
        }
        if (any != 0) return page;
        ChunkMemoryPool.give(page);
        return null;
    }

    private void addBlockLight(byte[][] pages, int section, byte[] sun) {
        byte[] page = pages[section];
        for (int y = 0; y < 16; y++)
            for (int z = 0; z < 16; z++) {
                int cell = (section * 16 + y) * LAYER + (z + 16) * SIDE + 16, out = y << 8 | z << 4;
                if (((long) EIGHT.get(level, cell) | (long) EIGHT.get(level, cell + 8)) == 0) continue;
                for (int x = 0; x < 16; x++) {
                    int value = level[cell + x];
                    if (value == 0) continue;
                    if (page == null) page = ChunkMemoryPool.page(true);
                    else if (page == sun) page = ChunkMemoryPool.copy(page);
                    page[out | x] |= (byte) value;
                }
            }
        pages[section] = page;
    }
}
