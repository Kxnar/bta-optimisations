package dev.kxnar.bta.lighting;

import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkMemoryPool;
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
    /** The 3x3 columns are 48 blocks wide. A cell is y * LAYER + z * SIDE + x. */
    static final int SIDE = 48, LAYER = SIDE * SIDE;
    /** What to add to a cell to get to the one next to it: west, east, north, south, down and up. */
    private static final int[] NEIGHBOUR_STEPS = {-1, 1, -SIDE, SIDE, -LAYER, LAYER};

    /** Loss when light enters a block, at least 1 and at most 15. */
    byte[] lossById;

    /** Light that a block gives off, from 0 to 15. */
    byte[] emissionById;

    final byte[] level = new byte[LAYER * 256];
    /** Everything in {@link #level} outside these cells is zero. */
    private int lowestLit = Integer.MAX_VALUE, highestLit = -1;

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    /** Reads eight levels at once. */
    private static final VarHandle EIGHT_BYTES =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());
    /** Height map of the 3x3 columns. Everything at or above it sees the sky. */
    private final int[] heights = new int[LAYER];
    /** Distance in blocks from the centre column. */
    private static final byte[] DISTANCE = new byte[LAYER];

    /** Block arrays by section and column: height / 16 * 9 + column. Null for air. */
    final short[][] blocks = new short[16 * 9][];
    /** Cells that have been given a level and still have to spread it, by that level. */
    int[][] queues = new int[16][4096];

    final int[] queueSizes = new int[16];

    private final LavaLighting lava = new LavaLighting(this);

    static {
        for (int z = 0; z < SIDE; z++)
            for (int x = 0; x < SIDE; x++)
                DISTANCE[z * SIDE + x] =
                        (byte) (Math.max(0, Math.max(16 - x, x - 31)) + Math.max(0, Math.max(16 - z, z - 31)));
    }

    /** Up to which height the last column had lava around it that is dark or might be, or -1. */
    public int unlitLavaHeight() {
        return lava.unlitLavaHeight;
    }

    private void readBlockTables() {
        int[] opacity = Blocks.lightBlock, emission = Blocks.lightEmission;
        lossById = new byte[BlockCells.ID_COUNT];
        emissionById = new byte[BlockCells.ID_COUNT];
        for (int id = 0; id < BlockCells.ID_COUNT && id < opacity.length; id++) {
            lossById[id] = (byte) Math.max(1, Math.min(15, opacity[id]));
            emissionById[id] = (byte) Math.max(0, Math.min(15, emission[id]));
        }
    }

    /** Blocks that emit light, packed as y<<8 | z<<4 | x. */
    public static int[] findLightSources(Chunk chunk) {
        int[] emission = Blocks.lightEmission;
        int[] found = new int[64];
        int count = 0;
        for (int i = 0; i < 16; i++) {
            short[] ids = chunk.getSection(i).blocks;
            if (ids == null) continue;
            for (int k = 0; k < 4096; k++) {
                int id = ids[k];
                if (id == 0 || emission[id & BlockCells.ID_MASK] == 0) continue;
                if (count == found.length) found = Arrays.copyOf(found, count * 2);
                found[count++] = i << 12 | k;
            }
        }
        return count == found.length ? found : Arrays.copyOf(found, count);
    }

    /** The block id of a cell. */
    int id(int cell) {
        int y = cell / LAYER, rest = cell - y * LAYER, z = rest / SIDE, x = rest - z * SIDE;
        short[] ids = blocks[(y >> 4) * 9 + (z >> 4) * 3 + (x >> 4)];
        return BlockCells.id(ids, BlockCells.index(x, y, z));
    }

    /** Gives a cell this level. {@link #spread} goes on from there. */
    void push(int cell, int value) {
        level[cell] = (byte) value;
        if (cell < lowestLit) lowestLit = cell;
        if (cell > highestLit) highestLit = cell;
        int count = queueSizes[value];
        int[] list = queues[value];
        if (count == list.length) queues[value] = list = Arrays.copyOf(list, count * 2);
        list[count] = cell;
        queueSizes[value] = count + 1;
    }

    /** Whether a section may have a level other than zero. */
    private boolean mayHaveLight(int section) {
        return highestLit >= section * 16 * LAYER && lowestLit < (section + 1) * 16 * LAYER;
    }

    /** The whole array does not fit in the cache of a core, and light seldom gets far from the surface. */
    void clear() {
        if (highestLit >= 0) Arrays.fill(level, lowestLit, highestLit + 1, (byte) 0);
        lowestLit = Integer.MAX_VALUE;
        highestLit = -1;
        if (AUDIT)
            for (byte value : level) if (value != 0) throw new AssertionError("light left over from another column");
    }

    /**
     * @param chunks the 3x3 around the column in z*3+x order
     * @param lightSources the emitting blocks of each
     * @return one page of packed light per section, sky in the high half. A
     *         null page is unlit. Uniform full sunlight uses the given page.
     */
    public byte[][] solve(Chunk[] chunks, int[][] lightSources, boolean sky, byte[] sunlightPage) {
        if (lossById == null) readBlockTables();
        for (int i = 0; i < 9; i++) {
            var chunk = chunks[i];
            for (int y = 0; y < 16; y++) blocks[y * 9 + i] = chunk.getSection(y).blocks;
        }
        byte[][] pages = new byte[16][];
        if (sky) {
            spreadDaylight(chunks);
            for (int section = 0; section < 16; section++) pages[section] = skyPage(section, sunlightPage);
            clear();
        }
        if (spreadBlockLight(chunks, lightSources)) {
            for (int section = 0; section < 16; section++)
                if (mayHaveLight(section)) addBlockLight(pages, section, sunlightPage);
            clear();
        }
        Arrays.fill(blocks, null);
        return pages;
    }

    private void spreadDaylight(Chunk[] chunks) {
        int[] height = this.heights;
        for (int chunkZ = 0; chunkZ < 3; chunkZ++)
            for (int chunkX = 0; chunkX < 3; chunkX++) {
                short[] map = chunks[chunkZ * 3 + chunkX].heightMap;
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) height[(chunkZ * 16 + z) * SIDE + chunkX * 16 + x] = map[z << 4 | x];
            }
        Arrays.fill(queueSizes, 0);
        byte[] loss = this.lossById, level = this.level;
        for (int z = 2; z < SIDE - 2; z++)
            for (int x = 2; x < SIDE - 2; x++) {
                int column = z * SIDE + x, distance = DISTANCE[column];
                if (distance > 13) continue;
                int top = height[column];
                if (top <= 0) continue;
                int bottom = Math.min(
                        Math.min(height[column - 1], height[column + 1]),
                        Math.min(height[column - SIDE], height[column + SIDE]));
                if (bottom >= top) bottom = top - 1;
                if (bottom < 0) bottom = 0;
                for (int y = top - 1; y >= bottom; y--) {
                    int cell = y * LAYER + column, value = 15 - loss[id(cell)];
                    if (value > distance) push(cell, value);
                }
                // An update at the very bottom would also find open sky below the world. BTA
                // makes none for a new column, so the underside of floating islands is dark.
            }
        spread(true);
    }

    /** The cell next to this one, or -1 outside of the 3x3 columns. Directions are those of {@link #NEIGHBOUR_STEPS}. */
    static int neighbour(int cell, int direction) {
        int x = cell % SIDE, z = cell / SIDE % SIDE, y = cell / LAYER;
        if (direction == 0
                ? x == 0
                : direction == 1
                        ? x == SIDE - 1
                        : direction == 2 ? z == 0 : direction == 3 ? z == SIDE - 1 : direction == 4 ? y == 0 : y == 255)
            return -1;
        return cell + NEIGHBOUR_STEPS[direction];
    }

    private boolean spreadBlockLight(Chunk[] chunks, int[][] lightSources) {
        lava.findUnlitLava(chunks, lightSources);
        Arrays.fill(queueSizes, 0);
        boolean any = false;
        for (int i = 0; i < 9; i++) {
            int originX = i % 3 * 16, originZ = i / 3 * 16;
            Chunk chunk = chunks[i];
            for (int source : lightSources[i]) {
                int y = source >> 8,
                        z = originZ + (source >> 4 & 15),
                        x = originX + (source & 15),
                        column = z * SIDE + x;
                short[] ids = blocks[(y >> 4) * 9 + i];
                // A live neighbour may have changed since its list was made.
                int value = ids == null ? 0 : emissionById[ids[source & 0xfff] & BlockCells.ID_MASK];
                if (value <= DISTANCE[column]) continue;
                int cell = y * LAYER + column;
                if (level[cell] >= value || lava.staysDark(cell)) continue;
                push(cell, value);
                any = true;
            }
        }
        if (any) spread(false);
        return any;
    }

    private void spread(boolean sky) {
        byte[] level = this.level, loss = this.lossById;
        int[] height = this.heights;
        for (int value0 = 15; value0 > 1; value0--) {
            int count = queueSizes[value0];
            int[] list = queues[value0];
            // Nothing pushes into its own bucket, since every step loses light.
            for (int i = 0; i < count; i++) {
                int cell = list[i];
                if (level[cell] != value0) continue;
                int y = cell / LAYER, column = cell - y * LAYER;
                int x = column % SIDE;
                for (int direction = 0; direction < 6; direction++) {
                    if (direction < 2) {
                        if (direction == 0 ? x == 0 : x == SIDE - 1) continue;
                    } else if (direction < 4) {
                        if (direction == 2 ? column < SIDE : column >= LAYER - SIDE) continue;
                    } else if (direction == 4 ? y == 0 : y == 255) continue;
                    int next = cell + NEIGHBOUR_STEPS[direction];
                    int valueThere = level[next];
                    if (valueThere >= value0 - 1) continue;
                    int columnThere = direction < 4 ? column + NEIGHBOUR_STEPS[direction] : column;
                    int nextY = direction < 4 ? y : direction == 4 ? y - 1 : y + 1;
                    if (sky && nextY >= height[columnThere]) continue;
                    int nextX = direction == 0 ? x - 1 : direction == 1 ? x + 1 : x,
                            nextZ = (columnThere - nextX) / SIDE;
                    short[] ids = blocks[(nextY >> 4) * 9 + (nextZ >> 4) * 3 + (nextX >> 4)];
                    int value = value0
                            - (ids == null ? 1 : loss[ids[BlockCells.index(nextX, nextY, nextZ)] & BlockCells.ID_MASK]);
                    if (value <= valueThere || value <= DISTANCE[columnThere]) continue;
                    push(next, value);
                }
            }
        }
    }

    private byte[] skyPage(int section, byte[] sunlightPage) {
        int bottom = section * 16;
        int lowest = 255, highest = 0;
        for (int z = 16; z < 32; z++)
            for (int x = 16; x < 32; x++) {
                int height = heights[z * SIDE + x];
                if (height < lowest) lowest = height;
                if (height > highest) highest = height;
            }
        if (highest <= bottom && sunlightPage != null) return sunlightPage;
        if (lowest >= bottom + 16 && !mayHaveLight(section)) return null;
        byte[] page = ChunkMemoryPool.takePage(false);
        int any = 0;
        for (int y = 0; y < 16; y++) {
            int worldY = bottom + y;
            for (int z = 0; z < 16; z++) {
                int column = (z + 16) * SIDE + 16, out = y << 8 | z << 4, cell = worldY * LAYER + column;
                for (int x = 0; x < 16; x++) {
                    int value = worldY >= heights[column + x] ? 15 : level[cell + x];
                    any |= value;
                    page[out | x] = (byte) (value << 4);
                }
            }
        }
        if (any != 0) return page;
        ChunkMemoryPool.giveBackPage(page);
        return null;
    }

    private void addBlockLight(byte[][] pages, int section, byte[] sunlightPage) {
        byte[] page = pages[section];
        for (int y = 0; y < 16; y++)
            for (int z = 0; z < 16; z++) {
                int cell = (section * 16 + y) * LAYER + (z + 16) * SIDE + 16, out = y << 8 | z << 4;
                if (((long) EIGHT_BYTES.get(level, cell) | (long) EIGHT_BYTES.get(level, cell + 8)) == 0) continue;
                for (int x = 0; x < 16; x++) {
                    int value = level[cell + x];
                    if (value == 0) continue;
                    if (page == null) page = ChunkMemoryPool.takePage(true);
                    else if (page == sunlightPage) page = ChunkMemoryPool.copyPage(page);
                    page[out | x] |= (byte) value;
                }
            }
        pages[section] = page;
    }
}
