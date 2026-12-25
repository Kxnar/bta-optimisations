package btaoptimisations.lighting;

import btaoptimisations.world.BlockCells;
import btaoptimisations.world.ChunkHooks;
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

    /** The same as BTA's LightUpdate: a box of blocks whose light has to be worked out again, both corners included. */
    static final class Update {
        boolean isSky;
        int lowX, lowY, lowZ, highX, highY, highZ;

        void set(boolean isSky, int lowX, int lowY, int lowZ, int highX, int highY, int highZ) {
            this.isSky = isSky;
            setBox(lowX, lowY, lowZ, highX, highY, highZ);
        }

        private void setBox(int lowX, int lowY, int lowZ, int highX, int highY, int highZ) {
            this.lowX = lowX;
            this.lowY = lowY;
            this.lowZ = lowZ;
            this.highX = highX;
            this.highY = highY;
            this.highZ = highZ;
        }

        /**
         * This should add 1 to each factor, but BTA does not either. So a box that is only one block thick has no volume, and
         * can grow without limit in {@link #expandToContain}.
         */
        private static int volume(int lowX, int lowY, int lowZ, int highX, int highY, int highZ) {
            return (highX - lowX) * (highY - lowY) * (highZ - lowZ);
        }

        /** Grows to include the other box, if that one is next to it and the volume hardly grows. Returns whether it did. */
        boolean expandToContain(int x, int y, int z, int endX, int endY, int endZ) {
            boolean isNear = x >= lowX - 1
                    && y >= lowY - 1
                    && z >= lowZ - 1
                    && endX <= highX + 1
                    && endY <= highY + 1
                    && endZ <= highZ + 1;
            if (!isNear) return false;
            x = Math.min(x, lowX);
            y = Math.min(y, lowY);
            z = Math.min(z, lowZ);
            endX = Math.max(endX, highX);
            endY = Math.max(endY, highY);
            endZ = Math.max(endZ, highZ);
            int growth = volume(x, y, z, endX, endY, endZ) - volume(lowX, lowY, lowZ, highX, highY, highZ);
            if (growth > 2) return false;
            setBox(x, y, z, endX, endY, endZ);
            return true;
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

    /** A stack. The objects beyond {@link #updateCount} are kept to be used again. */
    private Update[] updates = new Update[1024];

    private int updateCount;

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
        updateCount = 0;
    }

    public void decorationEnds(boolean completed) {
        if (height == 0) return;
        if (completed && updateCount > 0) runUpdates();
        height = 0;
        Arrays.fill(chunks, null);
    }

    /** Queues the updates of {@code Chunk.setBlockIdData} for a block below the surface. */
    public void blockChanged(int x, int y, int z, int height) {
        schedule(true, x, y, z, x, y, z);
        schedule(false, x, y, z, x, y, z);
        heightChanged(x, z, height);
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
        int heightThere = chunk == null ? 0 : chunk.heightMap[(z & 15) << 4 | x & 15];
        if (heightThere != height)
            schedule(true, x, Math.min(height, heightThere), z, x, Math.max(height, heightThere), z);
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
        for (int i = updateCount - 1; i >= Math.max(0, updateCount - MERGE_WINDOW); i--)
            if (updates[i].isSky == isSky && updates[i].expandToContain(x, y, z, highX, highY, highZ)) return;
        if (updateCount == updates.length) updates = Arrays.copyOf(updates, updateCount * 2);
        if (updates[updateCount] == null) updates[updateCount] = new Update();
        updates[updateCount++].set(isSky, x, y, z, highX, highY, highZ);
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
        while (updateCount > 0) {
            var update = updates[--updateCount];
            if (!update.isSky && update.lowY < height) isChanged |= perform(update);
        }
        if (isChanged) for (int i = 0; i < 9; i++) store(i);
    }

    /** Where a row of 16 blocks along x starts in {@link #ids} and {@link #level}. */
    private static int row(int column, int y, int z) {
        return y * LAYER + (column / 3 * 16 + z) * SIDE + column % 3 * 16;
    }

    private void load(int column) {
        byte[] light = of(chunks[column]);
        for (int y = 0; y < height; y++) {
            short[] blocks = chunks[column].getSection(y >> 4).blocks;
            for (int z = 0; z < 16; z++) {
                int from = y << 8 | z << 4, to = row(column, y, z);
                if (blocks == null) Arrays.fill(ids, to, to + 16, (short) 0);
                else System.arraycopy(blocks, from & 0xfff, ids, to, 16);
                if (light == null || from >= light.length) Arrays.fill(level, to, to + 16, (byte) 0);
                else System.arraycopy(light, from, level, to, 16);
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
    private boolean perform(Update update) {
        // Copy everything first. The object is off the stack, so schedule() may reuse it while this runs.
        int highX = update.highX - originX * 16, highY = update.highY, highZ = update.highZ - originZ * 16;
        int firstX = Math.max(0, update.lowX - originX * 16), lastX = Math.min(SIDE - 1, highX);
        int firstY = Math.max(0, update.lowY), lastY = Math.min(height - 1, highY);
        int firstZ = Math.max(0, update.lowZ - originZ * 16), lastZ = Math.min(SIDE - 1, highZ);
        boolean isChanged = false;
        for (int x = firstX; x <= lastX; x++)
            for (int z = firstZ; z <= lastZ; z++)
                for (int y = firstY; y <= lastY; y++) {
                    int cell = y * LAYER + z * SIDE + x, id = ids[cell] & BlockCells.ID_MASK;
                    int loss = Blocks.lightBlock[id], value = Blocks.lightEmission[id];
                    if (loss < MAX_LIGHT) value = Math.max(value, brightestNeighbour(x, y, z) - Math.max(1, loss));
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
        return isChanged;
    }

    private void scheduleNeighbour(int x, int y, int z, int value) {
        if ((x | y | z) < 0 || x >= SIDE || z >= SIDE || y >= height) return;
        int cell = y * LAYER + z * SIDE + x;
        if (level[cell] == Math.max(value, Blocks.lightEmission[ids[cell] & BlockCells.ID_MASK])) return;
        x += originX * 16;
        z += originZ * 16;
        schedule(false, x, y, z, x, y, z);
    }
}
