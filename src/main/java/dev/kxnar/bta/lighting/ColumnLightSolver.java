package dev.kxnar.bta.lighting;

import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkMemoryPool;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Works out the sky and block light of a new column in one go. Each block ends up with
 * {@code max(emission, brightest neighbour - max(1, opacity))}, which is what BTA's queue of updates arrives at slowly.
 *
 * <p>This is a flood fill in order of brightness: first all cells with level 15 pass on their light, then those with 14,
 * and so on. Light only gets weaker on its way, so a cell is final once its turn comes. Light also loses at least one
 * level per block, so only the nearest 14 blocks of the neighbouring columns matter.
 *
 * <p>Each thread needs its own solver.
 */
public final class ColumnLightSolver {
    /** The 3 x 3 columns are 48 blocks wide. A cell is an index: {@code y * LAYER + z * SIDE + x}. */
    static final int SIDE = 48, LAYER = SIDE * SIDE;
    /** What to add to a cell to get to its neighbour: west, east, north, south, down and up. */
    private static final int[] NEIGHBOUR_STEPS = {-1, 1, -SIDE, SIDE, -LAYER, LAYER};

    /** Shared immutable block opacity/emission tables, built once lazily so solvers do not allocate 32 KB each. */
    private static final class BlockTables {
        final byte[] loss = new byte[BlockCells.ID_COUNT];
        final byte[] emission = new byte[BlockCells.ID_COUNT];
        final int minEmissiveId;

        BlockTables() {
            int[] opacity = Blocks.lightBlock, emit = Blocks.lightEmission;
            int minEmit = Integer.MAX_VALUE;
            int limit = Math.min(BlockCells.ID_COUNT, opacity.length);
            for (int id = 0; id < limit; id++) {
                loss[id] = (byte) Math.max(1, Math.min(15, opacity[id]));
                int e = Math.max(0, Math.min(15, emit[id]));
                emission[id] = (byte) e;
                if (e != 0 && id < minEmit) minEmit = id;
            }
            minEmissiveId = minEmit;
        }
    }

    private static volatile BlockTables sharedTables;
    private static final int[] EMPTY_SOURCES = new int[0];
    private static final ThreadLocal<int[]> SOURCE_SCRATCH = ThreadLocal.withInitial(() -> new int[256]);

    private static BlockTables tables() {
        BlockTables t = sharedTables;
        if (t == null) sharedTables = t = new BlockTables();
        return t;
    }

    /** By block id: how many levels light loses when it enters the block, from 1 to 15. */
    byte[] lossById;

    /** By block id: the light that the block gives off, from 0 to 15. */
    byte[] emissionById;

    /** By cell. All zero between two uses. */
    final byte[] level = new byte[LAYER * 256];
    /** The first and last cell that was given a level, and how many cells were pushed since last clear. */
    private int lowestLit = Integer.MAX_VALUE, highestLit = -1, pushedCount;

    /** Min and max height in the centre 16 x 16 column, computed during {@link #spreadDaylight}. */
    private int centreMinHeight, centreMaxHeight;

    /** Reads eight bytes at any index as one long. If it is 0, so are all eight. */
    private static final VarHandle EIGHT_BYTES =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());
    /** By {@code z * SIDE + x}: the height from which on a block sees the sky. */
    private final int[] heights = new int[LAYER];
    /** By {@code z * SIDE + x}: how many steps it is to the column in the middle. Light weaker than this never gets there. */
    private static final byte[] DISTANCE = new byte[LAYER];

    /** The blocks of each section by {@code y / 16 * 9 + column}. Null for air. */
    final short[][] blocks = new short[16 * 9][];
    /** By level: the cells that have been given this level and still have to pass it on. */
    int[][] queues = new int[16][4096];

    final int[] queueSizes = new int[16];

    private final LavaLighting lava = new LavaLighting(this);

    static {
        for (int z = 0; z < SIDE; z++)
            for (int x = 0; x < SIDE; x++)
                DISTANCE[z * SIDE + x] =
                        (byte) (Math.max(0, Math.max(16 - x, x - 31)) + Math.max(0, Math.max(16 - z, z - 31)));
    }

    /** The height of the highest dark lava around the last column, or -1. */
    public int unlitLavaHeight() {
        return lava.unlitLavaHeight;
    }

    private void readBlockTables() {
        BlockTables t = tables();
        lossById = t.loss;
        emissionById = t.emission;
    }

    /** The blocks that give off light, each as {@code y << 8 | z << 4 | x}, from the lowest to the highest. */
    public static int[] findLightSources(Chunk chunk) {
        BlockTables t = tables();
        byte[] emission = t.emission;
        int minEmit = t.minEmissiveId;
        int[] found = SOURCE_SCRATCH.get();
        int count = 0;
        for (int section = 0; section < 16; section++) {
            short[] ids = chunk.getSection(section).blocks;
            if (ids == null) continue;
            int secBase = section << 12;
            for (int cell = 0; cell < 4096; cell++) {
                int id = ids[cell] & BlockCells.ID_MASK;
                if (id < minEmit || emission[id] == 0) continue;
                if (count == found.length) {
                    found = Arrays.copyOf(found, count * 2);
                    SOURCE_SCRATCH.set(found);
                }
                found[count++] = secBase | cell;
            }
        }
        return count == 0 ? EMPTY_SOURCES : Arrays.copyOf(found, count);
    }

    int id(int cell) {
        int y = cell / LAYER, rest = cell - y * LAYER, z = rest / SIDE, x = rest - z * SIDE;
        short[] ids = blocks[(y >> 4) * 9 + (z >> 4) * 3 + (x >> 4)];
        return BlockCells.id(ids, BlockCells.index(x, y, z));
    }

    /** Sets the level of a cell, and queues it to pass on its light. */
    void push(int cell, int value) {
        level[cell] = (byte) value;
        if (cell < lowestLit) lowestLit = cell;
        if (cell > highestLit) highestLit = cell;
        pushedCount++;
        int count = queueSizes[value];
        int[] list = queues[value];
        if (count == list.length) queues[value] = list = Arrays.copyOf(list, count * 2);
        list[count] = cell;
        queueSizes[value] = count + 1;
    }

    /** False only if all levels in this section are zero. */
    private boolean mayHaveLight(int section) {
        return highestLit >= section * 16 * LAYER && lowestLit < (section + 1) * 16 * LAYER;
    }

    void clear() {
        // When only a sparse set of cells was touched (common for block light), zeroing via the queues keeps writes in
        // L1 instead of blasting tens of kilobytes of L2 with Arrays.fill.
        if (highestLit >= 0) {
            int span = highestLit - lowestLit + 1;
            if (pushedCount * 16 < span) {
                byte[] lvl = this.level;
                int[][] qs = this.queues;
                int[] sizes = this.queueSizes;
                for (int q = 1; q < 16; q++) {
                    int n = sizes[q];
                    if (n == 0) continue;
                    int[] list = qs[q];
                    for (int i = 0; i < n; i++) lvl[list[i]] = 0;
                }
            } else {
                Arrays.fill(level, lowestLit, highestLit + 1, (byte) 0);
            }
        }
        lowestLit = Integer.MAX_VALUE;
        highestLit = -1;
        pushedCount = 0;
        if (Audit.ON)
            for (byte value : level) if (value != 0) throw new AssertionError("light left over from another column");
    }

    /**
     * @param chunks the 3 x 3 columns, by z and then x
     * @param lightSources what {@link #findLightSources} returns for each
     * @param hasSky false in dimensions with a ceiling
     * @param sunlightPage what to return for a section that is in full daylight everywhere, or null for a new array
     * @return for each section 4096 bytes with sky light in the upper four bits and block light in the lower four, or null
     *     if it is dark
     */
    public byte[][] solve(Chunk[] chunks, int[][] lightSources, boolean hasSky, byte[] sunlightPage) {
        if (lossById == null) readBlockTables();
        for (int i = 0; i < 9; i++) {
            var chunk = chunks[i];
            for (int y = 0; y < 16; y++) blocks[y * 9 + i] = chunk.getSection(y).blocks;
        }
        byte[][] pages = new byte[16][];
        if (hasSky) {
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
        int minH = 255, maxH = 0;
        for (int chunkZ = 0; chunkZ < 3; chunkZ++)
            for (int chunkX = 0; chunkX < 3; chunkX++) {
                short[] map = chunks[chunkZ * 3 + chunkX].heightMap;
                boolean isCentre = chunkZ == 1 && chunkX == 1;
                for (int z = 0; z < 16; z++) {
                    int dst = (chunkZ * 16 + z) * SIDE + chunkX * 16;
                    int src = z << 4;
                    if (isCentre) {
                        for (int x = 0; x < 16; x++) {
                            int h = map[src | x];
                            height[dst + x] = h;
                            if (h < minH) minH = h;
                            if (h > maxH) maxH = h;
                        }
                    } else {
                        for (int x = 0; x < 16; x++) height[dst + x] = map[src | x];
                    }
                }
            }
        centreMinHeight = minH;
        centreMaxHeight = maxH;
        Arrays.fill(queueSizes, 0);
        byte[] loss = this.lossById;
        short[][] blocks = this.blocks;
        for (int z = 2; z < SIDE - 2; z++) {
            int chunkZ = (z >> 4) * 3, lz = (z & 15) << 4, rowBase = z * SIDE;
            for (int x = 2; x < SIDE - 2; x++) {
                int column = rowBase + x, distance = DISTANCE[column];
                if (distance > 13) continue;
                int top = height[column];
                if (top <= 0) continue;
                // Daylight gets in at the surface, and at the side of a block that has a lower neighbour.
                int bottom = Math.min(
                        Math.min(height[column - 1], height[column + 1]),
                        Math.min(height[column - SIDE], height[column + SIDE]));
                if (bottom >= top) bottom = top - 1;
                if (bottom < 0) bottom = 0;
                int chunkIdx = chunkZ + (x >> 4);
                int xzIdx = lz | (x & 15);
                int cachedSec = -1;
                short[] ids = null;
                for (int y = top - 1; y >= bottom; y--) {
                    int sec = y >> 4;
                    if (sec != cachedSec) {
                        cachedSec = sec;
                        ids = blocks[sec * 9 + chunkIdx];
                    }
                    int cellLoss = ids == null ? 1 : loss[ids[(y & 15) << 8 | xzIdx] & BlockCells.ID_MASK];
                    int value = 15 - cellLoss;
                    if (value > distance) push(y * LAYER + column, value);
                }
                // This looks wrong but matches BTA: there is open sky below the world, too, but BTA makes no update
                // there for a new column. So the underside of floating islands stays dark.
            }
        }
        spread(true);
    }

    /**
     * The neighbour of a cell, or -1 if it is outside the 3 x 3 columns.
     *
     * @param direction an index into {@link #NEIGHBOUR_STEPS}
     */
    static int neighbour(int cell, int direction) {
        int x = cell % SIDE, z = cell / SIDE % SIDE, y = cell / LAYER;
        boolean isAtBorder = switch (direction) {
            case 0 -> x == 0;
            case 1 -> x == SIDE - 1;
            case 2 -> z == 0;
            case 3 -> z == SIDE - 1;
            case 4 -> y == 0;
            default -> y == 255;
        };
        return isAtBorder ? -1 : cell + NEIGHBOUR_STEPS[direction];
    }

    private boolean spreadBlockLight(Chunk[] chunks, int[][] lightSources) {
        lava.findUnlitLava(chunks, lightSources);
        Arrays.fill(queueSizes, 0);
        boolean any = false;
        for (int i = 0; i < 9; i++) {
            int originX = i % 3 * 16, originZ = i / 3 * 16;
            for (int source : lightSources[i]) {
                int y = source >> 8,
                        z = originZ + (source >> 4 & 15),
                        x = originX + (source & 15),
                        column = z * SIDE + x;
                short[] ids = blocks[(y >> 4) * 9 + i];
                // A loaded neighbour may have changed since its list was made.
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
        byte[] level = this.level, loss = this.lossById, distance = DISTANCE;
        int[] height = this.heights;
        short[][] blocks = this.blocks;
        for (int currentLevel = 15; currentLevel > 1; currentLevel--) {
            int count = queueSizes[currentLevel];
            if (count == 0) continue;
            int[] list = queues[currentLevel];
            int maxNext = currentLevel - 1;
            // The queue does not grow meanwhile, because light loses at least one level per step.
            for (int i = 0; i < count; i++) {
                int cell = list[i];
                if (level[cell] != currentLevel) continue;
                int y = cell / LAYER, column = cell - y * LAYER;
                int z = column / SIDE, x = column - z * SIDE;
                int ySec9 = (y >> 4) * 9, yOff = (y & 15) << 8;
                int zChunk3 = (z >> 4) * 3, xChunk = x >> 4;
                int zOff = (z & 15) << 4, lx = x & 15;

                // West (x - 1)
                if (x > 0) {
                    int next = cell - 1, col = column - 1;
                    int lvlThere = level[next], dist = distance[col];
                    if (maxNext > lvlThere && maxNext > dist && (!sky || y < height[col])) {
                        int nx = x - 1;
                        short[] ids = blocks[ySec9 + zChunk3 + (nx >> 4)];
                        int newVal = currentLevel
                                - (ids == null ? 1 : loss[ids[yOff | zOff | (nx & 15)] & BlockCells.ID_MASK]);
                        if (newVal > lvlThere && newVal > dist) push(next, newVal);
                    }
                }
                // East (x + 1)
                if (x < SIDE - 1) {
                    int next = cell + 1, col = column + 1;
                    int lvlThere = level[next], dist = distance[col];
                    if (maxNext > lvlThere && maxNext > dist && (!sky || y < height[col])) {
                        int nx = x + 1;
                        short[] ids = blocks[ySec9 + zChunk3 + (nx >> 4)];
                        int newVal = currentLevel
                                - (ids == null ? 1 : loss[ids[yOff | zOff | (nx & 15)] & BlockCells.ID_MASK]);
                        if (newVal > lvlThere && newVal > dist) push(next, newVal);
                    }
                }
                // North (z - 1)
                if (z > 0) {
                    int next = cell - SIDE, col = column - SIDE;
                    int lvlThere = level[next], dist = distance[col];
                    if (maxNext > lvlThere && maxNext > dist && (!sky || y < height[col])) {
                        int nz = z - 1;
                        short[] ids = blocks[ySec9 + (nz >> 4) * 3 + xChunk];
                        int newVal = currentLevel
                                - (ids == null ? 1 : loss[ids[yOff | (nz & 15) << 4 | lx] & BlockCells.ID_MASK]);
                        if (newVal > lvlThere && newVal > dist) push(next, newVal);
                    }
                }
                // South (z + 1)
                if (z < SIDE - 1) {
                    int next = cell + SIDE, col = column + SIDE;
                    int lvlThere = level[next], dist = distance[col];
                    if (maxNext > lvlThere && maxNext > dist && (!sky || y < height[col])) {
                        int nz = z + 1;
                        short[] ids = blocks[ySec9 + (nz >> 4) * 3 + xChunk];
                        int newVal = currentLevel
                                - (ids == null ? 1 : loss[ids[yOff | (nz & 15) << 4 | lx] & BlockCells.ID_MASK]);
                        if (newVal > lvlThere && newVal > dist) push(next, newVal);
                    }
                }
                // Down & Up share column, distance, chunkIdx and xzOff.
                int colDist = distance[column];
                if (maxNext > colDist) {
                    int chunkIdx = zChunk3 + xChunk, xzOff = zOff | lx;
                    // Down (y - 1)
                    if (y > 0) {
                        int next = cell - LAYER, ny = y - 1;
                        int lvlThere = level[next];
                        if (maxNext > lvlThere && (!sky || ny < height[column])) {
                            short[] ids = blocks[(ny >> 4) * 9 + chunkIdx];
                            int newVal = currentLevel
                                    - (ids == null ? 1 : loss[ids[(ny & 15) << 8 | xzOff] & BlockCells.ID_MASK]);
                            if (newVal > lvlThere && newVal > colDist) push(next, newVal);
                        }
                    }
                    // Up (y + 1)
                    if (y < 255) {
                        int next = cell + LAYER, ny = y + 1;
                        int lvlThere = level[next];
                        if (maxNext > lvlThere && (!sky || ny < height[column])) {
                            short[] ids = blocks[(ny >> 4) * 9 + chunkIdx];
                            int newVal = currentLevel
                                    - (ids == null ? 1 : loss[ids[(ny & 15) << 8 | xzOff] & BlockCells.ID_MASK]);
                            if (newVal > lvlThere && newVal > colDist) push(next, newVal);
                        }
                    }
                }
            }
        }
    }

    private byte[] skyPage(int section, byte[] sunlightPage) {
        int bottom = section * 16;
        if (centreMaxHeight <= bottom && sunlightPage != null) return sunlightPage;
        if (centreMinHeight >= bottom + 16 && !mayHaveLight(section)) return null;
        byte[] page = ChunkMemoryPool.takePage(false);
        // All values joined with |, so this is 0 only if all are.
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
                boolean isRowDark =
                        ((long) EIGHT_BYTES.get(level, cell) | (long) EIGHT_BYTES.get(level, cell + 8)) == 0;
                if (isRowDark) continue;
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
