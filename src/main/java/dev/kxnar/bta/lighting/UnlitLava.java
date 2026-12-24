package dev.kxnar.bta.lighting;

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
    private static final int WINDOW = 12, SIDE = 48, LAYER = SIDE * SIDE, REACH = 15;

    public static byte[] of(Chunk chunk) {
        return ((ChunkHooks) (Object) chunk).btaopt$embers();
    }

    private static void set(Chunk chunk, byte[] light) {
        ((ChunkHooks) (Object) chunk).btaopt$embers(light);
    }

    static boolean dark(byte[] light, int cell) {
        return light != null && cell < light.length && light[cell] == 0;
    }

    /** Block light that the column itself has stored for a block. */
    static int stored(Chunk chunk, int cell) {
        byte[] page = chunk.getSection(cell >> 12).lightData;
        return page == null ? 0 : page[cell & 0xfff] & 15;
    }

    /** For a column whose own light is all there is to know: whether any of its lamps are not lit. */
    public static void find(Chunk chunk, int[] lamps) {
        byte[] light = null;
        // From the highest down, so the first one says how long the array is.
        for (int i = lamps.length - 1; i >= 0 && light == null; i--)
            if (stored(chunk, lamps[i]) == 0) light = new byte[Math.min(256, (lamps[i] >> 8) + 1 + REACH) << 8];
        if (light != null)
            for (int s = 0; s << 12 < light.length; s++) {
                byte[] page = chunk.getSection(s).lightData;
                if (page != null)
                    for (int k = s << 12, end = Math.min(light.length, k + 4096); k < end; k++)
                        light[k] = (byte) (page[k & 0xfff] & 15);
            }
        // Others may be reading the old array.
        set(chunk, light);
    }

    /** A light update of a single block. */
    public static void touch(Chunk chunk, int cell) {
        byte[] light = of(chunk);
        if (dark(light, cell))
            light[cell] = (byte)
                    Blocks.lightEmission[
                            chunk.getSection(cell >> 12).blocks == null
                                    ? 0
                                    : chunk.getSection(cell >> 12).blocks[cell & 0xfff] & 0x3fff];
    }

    // ---- The updates of one decoration.

    private final Chunk[] held = new Chunk[9];
    private int cx, cz, height;
    private boolean ceiling;
    /** Layer, then the lowest and the highest corner. */
    private int[] boxes = new int[7 * 1024];

    private int size;

    /** Whether there is anything to find out. */
    public boolean on() {
        return height > 0;
    }

    public void enter(int x, int z, Chunk[] near, boolean ceiling) {
        height = 0;
        for (Chunk c : near) if (of(c) != null) height = Math.max(height, of(c).length >> 8);
        if (height == 0) return;
        System.arraycopy(near, 0, held, 0, 9);
        cx = x - 1;
        cz = z - 1;
        this.ceiling = ceiling;
        size = 0;
    }

    public void leave(boolean done) {
        if (height == 0) return;
        if (done && size > 0) run();
        height = 0;
        Arrays.fill(held, null);
    }

    /** Chunk.setBlockIdData for a block below the surface. */
    public void change(int x, int y, int z, int height) {
        add(true, x, y, z, x, y, z);
        add(false, x, y, z, x, y, z);
        gaps(x, z, height);
    }

    /** Chunk.lightGaps. Sky updates take up places among the last twelve too. */
    public void gaps(int x, int z, int height) {
        if (ceiling) return;
        gap(x - 1, z, height);
        gap(x + 1, z, height);
        gap(x, z - 1, height);
        gap(x, z + 1, height);
    }

    private void gap(int x, int z, int y) {
        Chunk c = column(x >> 4, z >> 4);
        int other = c == null ? 0 : c.heightMap[(z & 15) << 4 | x & 15];
        if (other != y) add(true, x, Math.min(y, other), z, x, Math.max(y, other), z);
    }

    private Chunk column(int x, int z) {
        x -= cx;
        z -= cz;
        return (x | z) < 0 || x > 2 || z > 2 ? null : held[z * 3 + x];
    }

    /** Block light at this moment, in the columns of a decoration. */
    public int light(int x, int y, int z) {
        Chunk c = height == 0 || y < 0 ? null : column(x >> 4, z >> 4);
        byte[] light = c == null ? null : of(c);
        int cell = y << 8 | (z & 15) << 4 | x & 15;
        return light == null || cell >= light.length ? 0 : light[cell];
    }

    /** LightingEngineLegacy.scheduleLightingUpdate */
    public void add(boolean sky, int x, int y, int z, int x1, int y1, int z1) {
        if (sky && ceiling || column((x + x1) / 2 >> 4, (z + z1) / 2 >> 4) == null) return;
        int layer = sky ? 1 : 0;
        int[] b = boxes;
        for (int at = size - 7, end = Math.max(0, size - WINDOW * 7); at >= end; at -= 7)
            if (b[at] == layer && grow(b, at + 1, x, y, z, x1, y1, z1)) return;
        if (size == b.length) boxes = b = Arrays.copyOf(b, size * 2);
        int at = size;
        size += 7;
        b[at] = layer;
        b[at + 1] = x;
        b[at + 2] = y;
        b[at + 3] = z;
        b[at + 4] = x1;
        b[at + 5] = y1;
        b[at + 6] = z1;
    }

    /** LightUpdate.expandToContain. Its sizes are one too small, so a flat box can grow without end. */
    public static boolean grow(int[] b, int o, int x, int y, int z, int x1, int y1, int z1) {
        if (x < b[o] - 1
                || y < b[o + 1] - 1
                || z < b[o + 2] - 1
                || x1 > b[o + 3] + 1
                || y1 > b[o + 4] + 1
                || z1 > b[o + 5] + 1) return false;
        x = Math.min(x, b[o]);
        y = Math.min(y, b[o + 1]);
        z = Math.min(z, b[o + 2]);
        x1 = Math.max(x1, b[o + 3]);
        y1 = Math.max(y1, b[o + 4]);
        z1 = Math.max(z1, b[o + 5]);
        if ((x1 - x) * (y1 - y) * (z1 - z) - (b[o + 3] - b[o]) * (b[o + 4] - b[o + 1]) * (b[o + 5] - b[o + 2]) > 2)
            return false;
        b[o] = x;
        b[o + 1] = y;
        b[o + 2] = z;
        b[o + 3] = x1;
        b[o + 4] = y1;
        b[o + 5] = z1;
        return true;
    }

    // ---- The queue. The nine columns lie next to each other here, up to the height that matters.

    private short[] ids = new short[0];
    private byte[] level = new byte[0];

    private void run() {
        int cells = height * LAYER;
        if (ids.length < cells) {
            ids = new short[cells];
            level = new byte[cells];
        }
        for (int i = 0; i < 9; i++) {
            byte[] light = of(held[i]);
            for (int y = 0; y < height; y++) {
                short[] from = held[i].getSection(y >> 4).blocks;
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
        while (size > 0) {
            size -= 7;
            // Daylight does not get down there without block changes that it would come from.
            if (boxes[size] == 0 && boxes[size + 2] < height)
                changed |= look(
                        boxes[size + 1] - cx * 16,
                        Math.max(0, boxes[size + 2]),
                        boxes[size + 3] - cz * 16,
                        boxes[size + 4] - cx * 16,
                        Math.min(height - 1, boxes[size + 5]),
                        boxes[size + 6] - cz * 16,
                        boxes[size + 5]);
        }
        if (changed)
            for (int i = 0; i < 9; i++) {
                byte[] light = of(held[i]);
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

    private int at(int x, int y, int z) {
        return (x | y | z) < 0 || x >= SIDE || z >= SIDE || y >= height ? 0 : level[y * LAYER + z * SIDE + x];
    }

    /** LightUpdate.performLightUpdate */
    private boolean look(int x0, int y0, int z0, int x1, int y1, int z1, int top) {
        boolean changed = false;
        for (int x = Math.max(0, x0); x <= Math.min(SIDE - 1, x1); x++)
            for (int z = Math.max(0, z0); z <= Math.min(SIDE - 1, z1); z++)
                for (int y = y0; y <= y1; y++) {
                    int cell = y * LAYER + z * SIDE + x,
                            id = ids[cell] & 0x3fff,
                            loss = Blocks.lightBlock[id],
                            glow = Blocks.lightEmission[id],
                            value = glow;
                    if (loss < 15) {
                        int most = Math.max(
                                Math.max(at(x - 1, y, z), at(x + 1, y, z)),
                                Math.max(
                                        Math.max(at(x, y - 1, z), at(x, y + 1, z)),
                                        Math.max(at(x, y, z - 1), at(x, y, z + 1))));
                        value = Math.max(glow, most - Math.max(1, loss));
                    }
                    if (level[cell] == value) continue;
                    level[cell] = (byte) value;
                    changed = true;
                    int next = Math.max(0, value - 1);
                    spread(x - 1, y, z, next);
                    spread(x, y - 1, z, next);
                    spread(x, y, z - 1, next);
                    if (x + 1 >= x1) spread(x + 1, y, z, next);
                    if (y + 1 >= top) spread(x, y + 1, z, next);
                    if (z + 1 >= z1) spread(x, y, z + 1, next);
                }
        return changed;
    }

    private void spread(int x, int y, int z, int value) {
        if ((x | y | z) < 0 || x >= SIDE || z >= SIDE || y >= height) return;
        int cell = y * LAYER + z * SIDE + x;
        if (level[cell] == Math.max(value, Blocks.lightEmission[ids[cell] & 0x3fff])) return;
        x += cx * 16;
        z += cz * 16;
        add(false, x, y, z, x, y, z);
    }
}
