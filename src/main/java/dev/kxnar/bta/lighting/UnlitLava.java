package dev.kxnar.bta.lighting;

import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkHooks;
import java.util.Arrays;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Finds out which lava stays dark in new terrain. Some does in BTA, so the same lava has to be dark here. Yes, this is an
 * entire fucking class whose only job is to leave the lights off.
 *
 * <p><b>Why it is dark.</b> BTA's generator puts lava into caves without a light update. A lake stays dark until an update
 * happens to cover one of its blocks, or light gets next to it. Updates come from blocks that decoration changes. BTA
 * merges an update with one of the last twelve in its queue if they are close, and then updates everything in the larger
 * box. So whether a lake lights up depends on the exact contents of that queue. This class runs the same queue after each
 * decoration, but only for block light and only up to the height of the highest dark lava.
 *
 * <p><b>What it stores.</b> A column with dark lava has an array of block light with the index
 * {@code y << 8 | z << 4 | x}, which ends a little above the highest dark lava. Players never see that light. Theirs comes
 * from {@link ColumnLightSolver}, which asks here which lava to leave dark.
 */
public final class UnlitLava {
    private static final int MAX_LIGHT = 15;
    /** BTA tries to merge a new update with this many of the last ones. */
    private static final int MERGE_WINDOW = 12;
    /** The width of three columns. */
    private static final int SIDE = 48, LAYER = SIDE * SIDE;

    public static byte[] of(Chunk chunk) {
        return ChunkHooks.of(chunk).btaopt$unlitLava();
    }

    private static void set(Chunk chunk, byte[] light) {
        ChunkHooks.of(chunk).btaopt$setUnlitLava(light);
    }

    static boolean isUnlit(byte[] light, int cell) {
        return light != null && cell < light.length && light[cell] == 0;
    }

    /** Block light that the column itself has stored for a block. */
    static int storedLight(Chunk chunk, int cell) {
        byte[] page = chunk.getSection(cell >> 12).lightData;
        return page == null ? 0 : page[cell & 0xfff] & 15;
    }

    /** Finds the dark lava of a column that was loaded from a save, by its stored light. */
    public static void find(Chunk chunk, int[] lightSources) {
        byte[] light = null;
        // From the highest down, so the first one says how long the array is.
        for (int i = lightSources.length - 1; i >= 0 && light == null; i--)
            if (storedLight(chunk, lightSources[i]) == 0)
                light = new byte[Math.min(256, (lightSources[i] >> 8) + 1 + MAX_LIGHT) << 8];
        if (light != null)
            for (int section = 0; section << 12 < light.length; section++) {
                byte[] page = chunk.getSection(section).lightData;
                if (page != null)
                    for (int cell = section << 12, end = Math.min(light.length, cell + 4096); cell < end; cell++)
                        light[cell] = (byte) (page[cell & 0xfff] & 15);
            }
        // Others may be reading the old array.
        set(chunk, light);
    }

    /** Does a light update of a single block. */
    public static void touch(Chunk chunk, int cell) {
        byte[] light = of(chunk);
        if (!isUnlit(light, cell)) return;
        int id = BlockCells.id(chunk.getSection(cell >> 12).blocks, cell & 0xfff);
        light[cell] = (byte) Blocks.lightEmission[id];
    }

    /** BTA merges each new box with the first of the last twelve that can grow to contain it. */
    static final class Updates {
        boolean[] sky = new boolean[1024];
        int[] lowX = new int[1024], lowY = new int[1024], lowZ = new int[1024];
        int[] highX = new int[1024], highY = new int[1024], highZ = new int[1024];
        int count;
        int lowestBlockY = Integer.MAX_VALUE;

        void clear() {
            count = 0;
            lowestBlockY = Integer.MAX_VALUE;
        }

        void add(boolean isSky, int x, int y, int z, int endX, int endY, int endZ) {
            if (!isSky) lowestBlockY = Math.min(lowestBlockY, y);
            int first = Math.max(0, count - MERGE_WINDOW);
            for (int i = count - 1; i >= first; i--) {
                if (sky[i] != isSky) continue;
                int lx = lowX[i], hx = highX[i];
                if (x < lx - 1 || endX > hx + 1) continue;
                int lz = lowZ[i], hz = highZ[i];
                if (z < lz - 1 || endZ > hz + 1) continue;
                int ly = lowY[i], hy = highY[i];
                if (y < ly - 1 || endY > hy + 1) continue;
                int x0 = Math.min(x, lx), x1 = Math.max(endX, hx);
                int y0 = Math.min(y, ly), y1 = Math.max(endY, hy);
                int z0 = Math.min(z, lz), z1 = Math.max(endZ, hz);
                // BTA counts a box one block thick as having no volume.
                int growth = (x1 - x0) * (y1 - y0) * (z1 - z0) - (hx - lx) * (hy - ly) * (hz - lz);
                if (growth > 2) continue;
                set(i, x0, y0, z0, x1, y1, z1);
                return;
            }
            if (count == sky.length) grow();
            sky[count] = isSky;
            set(count++, x, y, z, endX, endY, endZ);
        }

        private void set(int i, int x, int y, int z, int endX, int endY, int endZ) {
            lowX[i] = x;
            lowY[i] = y;
            lowZ[i] = z;
            highX[i] = endX;
            highY[i] = endY;
            highZ[i] = endZ;
        }

        private void grow() {
            int size = count * 2;
            sky = Arrays.copyOf(sky, size);
            lowX = Arrays.copyOf(lowX, size);
            lowY = Arrays.copyOf(lowY, size);
            lowZ = Arrays.copyOf(lowZ, size);
            highX = Arrays.copyOf(highX, size);
            highY = Arrays.copyOf(highY, size);
            highZ = Arrays.copyOf(highZ, size);
        }
    }

    // ---- The updates of one decoration.

    /** The nine columns around the decoration, by z and then x. */
    private final Chunk[] chunks = new Chunk[9];

    /** Chunk coordinates of the first of them. */
    private int originX, originZ;
    /** Only blocks below this height matter. 0 if there is no dark lava at all. */
    private int height;

    /** If so, there is no daylight. */
    private boolean hasCeiling;

    private final Updates updates = new Updates();

    /** Whether there is dark lava, so that updates matter. */
    public boolean enabled() {
        return height > 0;
    }

    public void decorationBegins(int x, int z, Chunk[] near, boolean hasCeiling) {
        height = 0;
        for (Chunk chunk : near) if (of(chunk) != null) height = Math.max(height, of(chunk).length >> 8);
        if (height == 0) return;
        System.arraycopy(near, 0, chunks, 0, 9);
        originX = x - 1;
        originZ = z - 1;
        this.hasCeiling = hasCeiling;
        updates.clear();
    }

    public void decorationEnds(boolean completed) {
        if (height == 0) return;
        if (completed && updates.lowestBlockY < height) runUpdates();
        height = 0;
        Arrays.fill(chunks, null);
    }

    /** Queues the updates of {@code Chunk.setBlockIdData} for a block below the surface. */
    public void blockChanged(int x, int y, int z, int height) {
        schedule(true, x, y, z, x, y, z);
        schedule(false, x, y, z, x, y, z);
        heightChanged(x, z, height);
    }

    /**
     * Faster overload when the caller already has the containing {@link Chunk}. Avoids redundant chunk-grid lookups for
     * blocks inside the held 3x3 area.
     */
    public void blockChanged(Chunk chunk, int x, int y, int z) {
        int cx = (x >> 4) - originX, cz = (z >> 4) - originZ;
        if ((cx | cz) < 0 || cx > 2 || cz > 2) {
            blockChanged(x, y, z, chunk.heightMap[(z & 15) << 4 | x & 15]);
            return;
        }
        if (!hasCeiling) schedulePointInBounds(true, x, y, z);
        schedulePointInBounds(false, x, y, z);
        if (hasCeiling) return;
        int lx = x & 15, lz = z & 15;
        short[] hm = chunk.heightMap;
        int col = lz << 4 | lx;
        int h = hm[col];
        if (lx > 0 && lx < 15 && lz > 0 && lz < 15) {
            int hw = hm[col - 1];
            if (hw != h) scheduleVerticalSkyInBounds(x - 1, z, h, hw);
            int he = hm[col + 1];
            if (he != h) scheduleVerticalSkyInBounds(x + 1, z, h, he);
            int hn = hm[col - 16];
            if (hn != h) scheduleVerticalSkyInBounds(x, z - 1, h, hn);
            int hs = hm[col + 16];
            if (hs != h) scheduleVerticalSkyInBounds(x, z + 1, h, hs);
        } else heightChanged(x, z, h);
    }

    /** The same as {@code Chunk.lightGaps}. These only update daylight, but they take up places in the merge window. */
    public void heightChanged(int x, int z, int height) {
        if (hasCeiling) return;
        updateBetween(x - 1, z, height);
        updateBetween(x + 1, z, height);
        updateBetween(x, z - 1, height);
        updateBetween(x, z + 1, height);
    }

    private void updateBetween(int x, int z, int height) {
        Chunk chunk = column(x >> 4, z >> 4);
        if (chunk == null) return;
        int heightThere = chunk.heightMap[(z & 15) << 4 | x & 15];
        if (heightThere != height) scheduleVerticalSkyInBounds(x, z, height, heightThere);
    }

    private Chunk column(int x, int z) {
        x -= originX;
        z -= originZ;
        // (x | z) has the sign bit if either of them does.
        return (x | z) < 0 || x > 2 || z > 2 ? null : chunks[z * 3 + x];
    }

    /** The current block light at a position in the world. */
    public int light(int x, int y, int z) {
        Chunk chunk = height == 0 || y < 0 ? null : column(x >> 4, z >> 4);
        byte[] light = chunk == null ? null : of(chunk);
        int cell = y << 8 | (z & 15) << 4 | x & 15;
        return light == null || cell >= light.length ? 0 : light[cell];
    }

    /** The same as {@code LightingEngineLegacy.scheduleLightingUpdate}. */
    public void schedule(boolean isSky, int x, int y, int z, int highX, int highY, int highZ) {
        if (isSky && hasCeiling || column((x + highX) / 2 >> 4, (z + highZ) / 2 >> 4) == null) return;
        updates.add(isSky, x, y, z, highX, highY, highZ);
    }

    private void scheduleVerticalSkyInBounds(int x, int z, int h1, int h2) {
        updates.add(true, x, Math.min(h1, h2), z, x, Math.max(h1, h2), z);
    }

    private void schedulePointInBounds(boolean isSky, int x, int y, int z) {
        updates.add(isSky, x, y, z, x, y, z);
    }

    // ---- Running the updates.

    /** The blocks and light of all nine columns up to {@link #height}, by {@code y * LAYER + z * SIDE + x}. */
    private short[] ids = new short[0];

    private byte[] level = new byte[0];

    private void runUpdates() {
        int cells = height * LAYER;
        if (ids.length < cells) {
            ids = new short[cells];
            level = new byte[cells];
        }
        for (int i = 0; i < 9; i++) load(i);
        boolean isChanged = false;
        while (updates.count > 0) {
            int idx = --updates.count;
            if (!updates.sky[idx] && updates.lowY[idx] < height) {
                isChanged |= perform(
                        updates.lowX[idx],
                        updates.lowY[idx],
                        updates.lowZ[idx],
                        updates.highX[idx],
                        updates.highY[idx],
                        updates.highZ[idx]);
            }
        }
        if (isChanged) for (int i = 0; i < 9; i++) store(i);
    }

    /** Where a row of 16 blocks along x starts in {@link #ids} and {@link #level}. */
    private static int row(int column, int y, int z) {
        return y * LAYER + (column / 3 * 16 + z) * SIDE + column % 3 * 16;
    }

    private void load(int column) {
        byte[] light = of(chunks[column]);
        int colZ = column / 3 * 16, colX = column % 3 * 16;
        int lightLen = light == null ? 0 : light.length;
        for (int y = 0; y < height; y++) {
            short[] blocks = chunks[column].getSection(y >> 4).blocks;
            int yBase = y * LAYER + colZ * SIDE + colX;
            int fromBase = y << 8;
            if (blocks == null) {
                for (int z = 0, to = yBase; z < 16; z++, to += SIDE) Arrays.fill(ids, to, to + 16, (short) 0);
            } else {
                int secFrom = fromBase & 0xfff;
                for (int z = 0, to = yBase; z < 16; z++, to += SIDE, secFrom += 16)
                    System.arraycopy(blocks, secFrom, ids, to, 16);
            }
            if (fromBase >= lightLen) {
                for (int z = 0, to = yBase; z < 16; z++, to += SIDE) Arrays.fill(level, to, to + 16, (byte) 0);
            } else {
                for (int z = 0, to = yBase, from = fromBase; z < 16; z++, to += SIDE, from += 16)
                    System.arraycopy(light, from, level, to, 16);
            }
        }
    }

    private void store(int column) {
        byte[] light = of(chunks[column]);
        if (light == null) return;
        for (int to = 0; to < light.length; to += 16)
            System.arraycopy(level, row(column, to >> 8, to >> 4 & 15), light, to, 16);
    }

    private int levelAt(int x, int y, int z) {
        return (x | y | z) < 0 || x >= SIDE || z >= SIDE || y >= height ? 0 : level[y * LAYER + z * SIDE + x];
    }

    private int brightestNeighbour(int x, int y, int z) {
        int west = levelAt(x - 1, y, z), east = levelAt(x + 1, y, z);
        int below = levelAt(x, y - 1, z), above = levelAt(x, y + 1, z);
        int north = levelAt(x, y, z - 1), south = levelAt(x, y, z + 1);
        return Math.max(Math.max(Math.max(west, east), Math.max(below, above)), Math.max(north, south));
    }

    /** The same as {@code LightUpdate.performLightUpdate}, for the part of the box that is in our arrays. */
    private boolean perform(int uLowX, int uLowY, int uLowZ, int uHighX, int uHighY, int uHighZ) {
        int highX = uHighX - originX * 16, highY = uHighY, highZ = uHighZ - originZ * 16;
        int firstX = Math.max(0, uLowX - originX * 16), lastX = Math.min(SIDE - 1, highX);
        int firstY = Math.max(0, uLowY), lastY = Math.min(height - 1, highY);
        int firstZ = Math.max(0, uLowZ - originZ * 16), lastZ = Math.min(SIDE - 1, highZ);
        boolean isChanged = false;
        short[] ids = this.ids;
        byte[] level = this.level;
        int[] lightBlock = Blocks.lightBlock, lightEmission = Blocks.lightEmission;
        int maxY = this.height - 1;
        for (int x = firstX; x <= lastX; x++) {
            boolean interiorX = x > 0 && x < SIDE - 1;
            for (int z = firstZ; z <= lastZ; z++) {
                boolean interiorXZ = interiorX && z > 0 && z < SIDE - 1;
                int zxOffset = z * SIDE + x;
                for (int y = firstY; y <= lastY; y++) {
                    int cell = y * LAYER + zxOffset, id = ids[cell] & BlockCells.ID_MASK;
                    int loss = lightBlock[id], value = lightEmission[id];
                    if (loss < MAX_LIGHT) {
                        int brightest;
                        if (interiorXZ && y > 0 && y < maxY) {
                            int w = level[cell - 1], e = level[cell + 1];
                            int d = level[cell - LAYER], u = level[cell + LAYER];
                            int n = level[cell - SIDE], s = level[cell + SIDE];
                            brightest = Math.max(Math.max(Math.max(w, e), Math.max(d, u)), Math.max(n, s));
                        } else {
                            brightest = brightestNeighbour(x, y, z);
                        }
                        value = Math.max(value, brightest - Math.max(1, loss));
                    }
                    if (level[cell] == value) continue;
                    level[cell] = (byte) value;
                    isChanged = true;
                    int next = Math.max(0, value - 1);
                    scheduleNeighbour(x - 1, y, z, next);
                    scheduleNeighbour(x, y - 1, z, next);
                    scheduleNeighbour(x, y, z - 1, next);
                    // The neighbours on the far side are still to come, unless this is the end of the box.
                    if (x + 1 >= highX) scheduleNeighbour(x + 1, y, z, next);
                    if (y + 1 >= highY) scheduleNeighbour(x, y + 1, z, next);
                    if (z + 1 >= highZ) scheduleNeighbour(x, y, z + 1, next);
                }
            }
        }
        return isChanged;
    }

    private void scheduleNeighbour(int x, int y, int z, int value) {
        if ((x | y | z) < 0 || x >= SIDE || z >= SIDE || y >= height) return;
        int cell = y * LAYER + z * SIDE + x;
        if (level[cell] == Math.max(value, Blocks.lightEmission[ids[cell] & BlockCells.ID_MASK])) return;
        schedulePointInBounds(false, x + originX * 16, y, z + originZ * 16);
    }
}
