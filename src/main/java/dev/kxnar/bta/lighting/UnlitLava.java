package dev.kxnar.bta.lighting;

import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkHooks;
import java.util.Arrays;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Lava that shines on nothing yet.
 *
 * BTA's generator puts lava into caves without a light update. It stays dark
 * until an update covers one of its blocks or light gets next to it, and then
 * the whole lake lights up, one block after the other. Updates come from the
 * blocks that decoration changes. BTA joins an update with one of the last
 * twelve in its queue if they are close, and looks at everything in the joined
 * box. The updates that spread light do the same to those that still wait. So
 * which lava stays dark depends on the queue, and this runs the same one after
 * each decoration, for block light around the lowest lava only.
 *
 * Such a column has an array of block light, as y<<8 | z<<4 | x, that ends a little
 * above its highest dark lava. The light that gets displayed comes from {@link ColumnLightSolver}.
 */
public final class UnlitLava {
    private static final int JOIN_WITH_LAST = 12, SIDE = 48, LAYER = SIDE * SIDE, MAX_LIGHT = 15;

    public static byte[] of(Chunk chunk) {
        return ((ChunkHooks) (Object) chunk).btaopt$embers();
    }

    private static void set(Chunk chunk, byte[] light) {
        ((ChunkHooks) (Object) chunk).btaopt$embers(light);
    }

    static boolean isUnlit(byte[] light, int cell) {
        return light != null && cell < light.length && light[cell] == 0;
    }

    /** Block light that the column itself has stored for a block. */
    static int storedLight(Chunk chunk, int cell) {
        byte[] page = chunk.getSection(cell >> 12).lightData;
        return page == null ? 0 : page[cell & 0xfff] & 15;
    }

    /** For a column whose own light is all there is to know: whether any of its lamps are not lit. */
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

    /** A light update of a single block. */
    public static void touch(Chunk chunk, int cell) {
        byte[] light = of(chunk);
        if (isUnlit(light, cell))
            light[cell] = (byte)
                    Blocks.lightEmission[
                            chunk.getSection(cell >> 12).blocks == null
                                    ? 0
                                    : chunk.getSection(cell >> 12).blocks[cell & 0xfff] & BlockCells.ID_MASK];
    }

    // ---- The updates of one decoration.

    private final Chunk[] chunks = new Chunk[9];
    private int originX, originZ, height;
    private boolean hasCeiling;
    /** Layer, then the lowest and the highest corner. */
    private int[] updates = new int[7 * 1024];

    private int updatesLength;

    /** Whether there is anything to find out. */
    public boolean enabled() {
        return height > 0;
    }

    public void decorationBegins(int x, int z, Chunk[] near, boolean ceiling) {
        height = 0;
        for (Chunk chunk : near) if (of(chunk) != null) height = Math.max(height, of(chunk).length >> 8);
        if (height == 0) return;
        System.arraycopy(near, 0, chunks, 0, 9);
        originX = x - 1;
        originZ = z - 1;
        this.hasCeiling = ceiling;
        updatesLength = 0;
    }

    public void decorationEnds(boolean completed) {
        if (height == 0) return;
        if (completed && updatesLength > 0) runUpdates();
        height = 0;
        Arrays.fill(chunks, null);
    }

    /** Chunk.setBlockIdData for a block below the surface. */
    public void blockChanged(int x, int y, int z, int height) {
        schedule(true, x, y, z, x, y, z);
        schedule(false, x, y, z, x, y, z);
        heightChanged(x, z, height);
    }

    /** Chunk.lightGaps. Sky updates take up places among the last twelve too. */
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
        return (x | z) < 0 || x > 2 || z > 2 ? null : chunks[z * 3 + x];
    }

    /** Block light at this moment, in the columns of a decoration. */
    public int light(int x, int y, int z) {
        Chunk chunk = height == 0 || y < 0 ? null : column(x >> 4, z >> 4);
        byte[] light = chunk == null ? null : of(chunk);
        int cell = y << 8 | (z & 15) << 4 | x & 15;
        return light == null || cell >= light.length ? 0 : light[cell];
    }

    /** LightingEngineLegacy.scheduleLightingUpdate */
    public void schedule(boolean sky, int x, int y, int z, int highX, int highY, int highZ) {
        if (sky && hasCeiling || column((x + highX) / 2 >> 4, (z + highZ) / 2 >> 4) == null) return;
        int layer = sky ? 1 : 0;
        int[] b = updates;
        for (int at = updatesLength - 7, end = Math.max(0, updatesLength - JOIN_WITH_LAST * 7); at >= end; at -= 7)
            if (b[at] == layer && expandToContain(b, at + 1, x, y, z, highX, highY, highZ)) return;
        if (updatesLength == b.length) updates = b = Arrays.copyOf(b, updatesLength * 2);
        int at = updatesLength;
        updatesLength += 7;
        b[at] = layer;
        b[at + 1] = x;
        b[at + 2] = y;
        b[at + 3] = z;
        b[at + 4] = highX;
        b[at + 5] = highY;
        b[at + 6] = highZ;
    }

    /** LightUpdate.expandToContain. Its sizes are one too small, so a flat box can grow without end. */
    public static boolean expandToContain(int[] boxes, int at, int x, int y, int z, int highX, int highY, int highZ) {
        if (x < boxes[at] - 1
                || y < boxes[at + 1] - 1
                || z < boxes[at + 2] - 1
                || highX > boxes[at + 3] + 1
                || highY > boxes[at + 4] + 1
                || highZ > boxes[at + 5] + 1) return false;
        x = Math.min(x, boxes[at]);
        y = Math.min(y, boxes[at + 1]);
        z = Math.min(z, boxes[at + 2]);
        highX = Math.max(highX, boxes[at + 3]);
        highY = Math.max(highY, boxes[at + 4]);
        highZ = Math.max(highZ, boxes[at + 5]);
        if ((highX - x) * (highY - y) * (highZ - z)
                        - (boxes[at + 3] - boxes[at])
                                * (boxes[at + 4] - boxes[at + 1])
                                * (boxes[at + 5] - boxes[at + 2])
                > 2) return false;
        boxes[at] = x;
        boxes[at + 1] = y;
        boxes[at + 2] = z;
        boxes[at + 3] = highX;
        boxes[at + 4] = highY;
        boxes[at + 5] = highZ;
        return true;
    }

    // ---- The queue. The nine columns lie next to each other here, up to the height that matters.

    private short[] ids = new short[0];
    private byte[] level = new byte[0];

    private void runUpdates() {
        int cells = height * LAYER;
        if (ids.length < cells) {
            ids = new short[cells];
            level = new byte[cells];
        }
        for (int i = 0; i < 9; i++) {
            byte[] light = of(chunks[i]);
            for (int y = 0; y < height; y++) {
                short[] from = chunks[i].getSection(y >> 4).blocks;
                for (int z = 0; z < 16; z++) {
                    int to = y * LAYER + (i / 3 * 16 + z) * SIDE + i % 3 * 16, row = y << 8 | z << 4;
                    if (from == null) Arrays.fill(ids, to, to + 16, (short) 0);
                    else System.arraycopy(from, row & 0xfff, ids, to, 16);
                    if (light == null || row >= light.length) Arrays.fill(level, to, to + 16, (byte) 0);
                    else System.arraycopy(light, row, level, to, 16);
                }
            }
        }
        boolean changed = false;
        while (updatesLength > 0) {
            updatesLength -= 7;
            // Daylight does not get down there without block changes that it would come from.
            if (updates[updatesLength] == 0 && updates[updatesLength + 2] < height)
                changed |= perform(
                        updates[updatesLength + 1] - originX * 16,
                        Math.max(0, updates[updatesLength + 2]),
                        updates[updatesLength + 3] - originZ * 16,
                        updates[updatesLength + 4] - originX * 16,
                        Math.min(height - 1, updates[updatesLength + 5]),
                        updates[updatesLength + 6] - originZ * 16,
                        updates[updatesLength + 5]);
        }
        if (changed)
            for (int i = 0; i < 9; i++) {
                byte[] light = of(chunks[i]);
                if (light != null)
                    for (int row = 0; row < light.length; row += 16)
                        System.arraycopy(
                                level,
                                (row >> 8) * LAYER + (i / 3 * 16 + (row >> 4 & 15)) * SIDE + i % 3 * 16,
                                light,
                                row,
                                16);
            }
    }

    private int levelAt(int x, int y, int z) {
        return (x | y | z) < 0 || x >= SIDE || z >= SIDE || y >= height ? 0 : level[y * LAYER + z * SIDE + x];
    }

    /** LightUpdate.performLightUpdate */
    private boolean perform(int lowX, int lowY, int lowZ, int highX, int highY, int highZ, int top) {
        boolean changed = false;
        for (int x = Math.max(0, lowX); x <= Math.min(SIDE - 1, highX); x++)
            for (int z = Math.max(0, lowZ); z <= Math.min(SIDE - 1, highZ); z++)
                for (int y = lowY; y <= highY; y++) {
                    int cell = y * LAYER + z * SIDE + x,
                            id = ids[cell] & BlockCells.ID_MASK,
                            loss = Blocks.lightBlock[id],
                            emission = Blocks.lightEmission[id],
                            value = emission;
                    if (loss < 15) {
                        int brightest = Math.max(
                                Math.max(levelAt(x - 1, y, z), levelAt(x + 1, y, z)),
                                Math.max(
                                        Math.max(levelAt(x, y - 1, z), levelAt(x, y + 1, z)),
                                        Math.max(levelAt(x, y, z - 1), levelAt(x, y, z + 1))));
                        value = Math.max(emission, brightest - Math.max(1, loss));
                    }
                    if (level[cell] == value) continue;
                    level[cell] = (byte) value;
                    changed = true;
                    int next = Math.max(0, value - 1);
                    scheduleNeighbour(x - 1, y, z, next);
                    scheduleNeighbour(x, y - 1, z, next);
                    scheduleNeighbour(x, y, z - 1, next);
                    if (x + 1 >= highX) scheduleNeighbour(x + 1, y, z, next);
                    if (y + 1 >= top) scheduleNeighbour(x, y + 1, z, next);
                    if (z + 1 >= highZ) scheduleNeighbour(x, y, z + 1, next);
                }
        return changed;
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
