package dev.kxnar.bta.mesh;

import java.util.Arrays;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePos;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * What each section of BTA's renderer grid shows, and which of them the camera
 * can see. A search starts in the camera's section and only passes from face to
 * face where {@link SectionOpenings} connects them, always away from the camera and only
 * inside the frustum. A straight line from the eye to any visible block follows
 * such a path, so a section that is not reached can only show through a gap that
 * rounding leaves between two faces. Unless {@link #all} is off, walls do not count
 * because of those, and the search only puts the sections in order.
 *
 * Sections come out nearest first: whatever hides part of another one comes before it. One thread at a time.
 */
public final class VisibleSections {
    // Before the instance below, which reads it.
    private static final boolean WALLS_HIDE = "fast".equals(System.getProperty("btaopt.caves"));
    public static final VisibleSections MAIN = new VisibleSections();
    private static final boolean SEARCH = !Boolean.getBoolean("btaopt.disable.occlusion");

    /** Two render passes per section, at {@code slot*2+pass}. */
    public static final int PASSES = 2;
    /** Stored packets, or -1. */
    public int[] address = new int[0];

    public int[] words;
    public MeshPacket[] parts;
    /** Block position of the section in each slot. */
    public int[] atX, atY, atZ;
    /** Packed extents of water, or 0. */
    public long[] waterBox = new long[0];
    /**
     * Everything it takes to draw the first pass of a slot, in one cache line. This thread sleeps between
     * frames, so what it reads usually comes from main memory, and lists are as slow as the lines they take.
     * The position, the address with its flags, the extent with {@link #KIND}, the number of quads,
     * {@link MeshPacket#starts}, two to a word, and one bit for each run that is empty.
     */
    public int[] rows = new int[0];
    /** Rows start at a multiple of 64 bytes, behind the header and some room. */
    public static final int ROW = 16, FIRST = 12, AT = 3, BOX = 4, QUADS = 6, RUNS = 7, EMPTY = 14;
    /** Where the upper word of the extent says how to read the runs. */
    public static final int KIND = 16;
    /** All quads in one run; runs, but none with holes; runs of both kinds; only {@link MeshPacket#starts} has them. */
    public static final int WHOLE = 0, FULL = 1, BOTH = 2, LONG = 3;
    /**
     * What the search needs of each column of sections, one bit per section: for each face and each other
     * one, from which sections one can see through to there ({@link SectionOpenings}), and then which of them have
     * any geometry, a first pass, and water.
     */
    private char[] walls = new char[0];

    private static final int WALLS = 40, ANY = 36, SOLID = 37, WATER = 38;
    /** Whether anything is known about a slot. */
    private boolean[] known = new boolean[0];
    /** Slot and position of those with geometry outside their cube, and where a slot is in there. */
    private int[] loose = new int[0], loosePos = new int[0];

    private int looseCount;

    /** Slots to draw, those that hide others first. */
    public int[] visible = new int[0], visibleSolid = new int[0], visibleWater = new int[0];

    public int count, solidCount, waterCount;
    /** The camera, as last given to {@link #update}. */
    public double eyeX, eyeY, eyeZ;
    /** Whether faces that point away from the eye may be skipped. */
    public boolean oneEye;
    /** Whether no visible section comes before one that hides part of it. */
    public boolean ordered;
    /**
     * List sections behind walls as well. Two faces that meet can leave out a pixel between them,
     * and BTA shows what is behind it, even if that is a cave no line of sight leads to.
     */
    public boolean all = !WALLS_HIDE;

    private boolean before;
    /** Changes whenever {@link #visible} or something shown in it does. */
    public long version;

    private MeshPacket.Store store;
    private int xs, ys, zs, nx, ny, nz, firstX, firstZ;
    /** Slot of the lowest section of each grid column, in world order. */
    private int[] columns = new int[0];
    /** The same in {@link #walls}. */
    private int[] stacks = new int[0];
    /**
     * Per grid column, one bit per layer: where the search came in along X and along Z, and what it reached.
     * One open layer lies below the world, and one above.
     */
    private int[] reach = new int[0];
    /** Lowest and highest layer of each grid column inside the frustum. */
    private float[] lowest = new float[0], highest = new float[0];

    private final float[] planes = new float[24];
    private float[] alongX = new float[0];
    private final Matrix4f clip = new Matrix4f(), last = new Matrix4f(), inverse = new Matrix4f();
    private final Vector4f eye = new Vector4f();
    private double baseX, baseY, baseZ;
    private boolean stale = true, covered;
    private long searches, reuses, reached, tested;

    public void store(MeshPacket.Store store) {
        this.store = store;
    }

    public MeshPacket.Store store() {
        return store;
    }

    /** Meshes in memory, for the debug screen. */
    public int stored() {
        return stored;
    }
    /** Entries of {@link #address} in use. The debug screen shows this in every frame, and there are many. */
    private int stored;

    // ---- Contents.

    /** BTA made a new grid. */
    void resize(int xs, int ys, int zs) {
        settle();
        for (int slot = 0; slot < address.length / 2; slot++) clear(slot);
        this.xs = nx = xs;
        this.ys = ys;
        this.zs = nz = zs;
        // One open layer above and below the world.
        ny = ys + 2;
        int slots = xs * ys * zs;
        address = new int[slots * 2];
        Arrays.fill(address, -1);
        words = new int[slots * 2];
        parts = new MeshPacket[slots * 2];
        atX = new int[slots];
        atY = new int[slots];
        atZ = new int[slots];
        waterBox = new long[slots];
        rows = new int[FIRST + slots * ROW];
        if (ys > 16) throw new IllegalArgumentException("height " + ys * 16);
        walls = new char[xs * zs * WALLS];
        for (int i = 0; i < walls.length; i++) if (i % WALLS < ANY) walls[i] = (char) -1;
        known = new boolean[slots];
        loose = new int[slots * 4];
        loosePos = new int[slots];
        Arrays.fill(loosePos, -1);
        looseCount = 0;
        visible = new int[slots];
        visibleSolid = new int[slots];
        visibleWater = new int[slots];
        count = solidCount = waterCount = 0;
        columns = new int[xs * zs];
        stacks = new int[xs * zs];
        if (store != null) store.expect(xs * zs);
        reach = new int[nx * nz * 3];
        lowest = new float[nx * nz];
        highest = new float[nx * nz];
        alongX = new float[nx];
        stale = true;
    }

    private static long packBox(byte[] bytes) {
        if (bytes == null) return 0L;
        return (bytes[0] & 0xffL)
                | (bytes[1] & 0xffL) << 8
                | (bytes[2] & 0xffL) << 16
                | (bytes[3] & 0xffL) << 24
                | (bytes[4] & 0xffL) << 32
                | (bytes[5] & 0xffL) << 40
                | Long.MIN_VALUE;
    }

    /** The grid now covers the square of columns that starts here. */
    void place(int firstX, int firstZ) {
        settle();
        this.firstX = firstX;
        this.firstZ = firstZ;
        for (int z = 0; z < zs; z++)
            for (int x = 0; x < xs; x++) {
                int sx = Math.floorMod(firstX + x, xs), sz = Math.floorMod(firstZ + z, zs);
                columns[z * xs + x] = sz * ys * xs + sx;
                stacks[z * xs + x] = (sz * xs + sx) * WALLS;
            }
        stale = true;
    }

    /** Notes what the search has to know of one slot. */
    private void note(int slot, long openings, boolean solid, boolean water) {
        char[] walls = this.walls;
        int row = slot / xs, at = (row / ys * xs + slot % xs) * WALLS, bit = 1 << row % ys;
        for (int i = 0; i < ANY; i++)
            walls[at + i] = (char) (walls[at + i] & ~bit | ((openings >>> i & 1) != 0 ? bit : 0));
        walls[at + ANY] = (char) (walls[at + ANY] & ~bit | (solid || water ? bit : 0));
        walls[at + SOLID] = (char) (walls[at + SOLID] & ~bit | (solid ? bit : 0));
        walls[at + WATER] = (char) (walls[at + WATER] & ~bit | (water ? bit : 0));
    }

    /** Forget one slot, which then counts as see-through. */
    void clear(int slot) {
        settle();
        clearFast(slot);
    }

    /** Forget all sections in a column after {@link #settle()}. */
    void clearColumn(int baseSlot, int ys, int xs) {
        for (int y = 0, slot = baseSlot; y < ys; y++, slot += xs) clearFast(slot);
    }

    private void clearFast(int slot) {
        int i = slot * 2;
        if (address[i] < 0 && address[i + 1] < 0 && !known[slot] && loosePos[slot] < 0) return;
        if (address[i] >= 0) {
            store.free(address[i], words[i]);
            address[i] = -1;
            stored--;
        }
        parts[i] = null;
        if (address[i + 1] >= 0) {
            store.free(address[i + 1], words[i + 1]);
            address[i + 1] = -1;
            stored--;
        }
        parts[i + 1] = null;
        int lp = loosePos[slot];
        if (lp >= 0) {
            int from = --looseCount * 4;
            loosePos[loose[from]] = lp;
            System.arraycopy(loose, from, loose, lp * 4, 4);
            loosePos[slot] = -1;
        }
        if (known[slot]) note(slot, SectionOpenings.ALL, false, false);
        known[slot] = false;
        waterBox[slot] = 0;
        stale = true;
    }

    void show(int slot, int x, int y, int z, SectionMesh mesh) {
        clear(slot);
        atX[slot] = x;
        atY[slot] = y;
        atZ[slot] = z;
        for (int pass = 0; pass < 2; pass++) {
            MeshPacket packet = pass == 0 ? mesh.solid : mesh.translucent;
            if (packet == null) continue;
            int i = slot * 2 + pass;
            MeshPacket trimmed = packet.trim();
            parts[i] = trimmed;
            if (store != null) {
                address[i] = store.put(packet);
                if (address[i] >= 0) stored++;
                words[i] = packet.size + 15 >> 4;
            }
            packet.release();
            if (pass == 0) {
                row(slot, address[i], trimmed);
            } else {
                waterBox[slot] = packBox(trimmed.box);
            }
            if (loosePos[slot] < 0 && packet.loose()) {
                loosePos[slot] = looseCount;
                int at = looseCount++ * 4;
                loose[at] = slot;
                loose[at + 1] = x;
                loose[at + 2] = y;
                loose[at + 3] = z;
            }
        }
        known[slot] = true;
        note(slot, mesh.openings, mesh.solid != null, mesh.translucent != null);
        stale = true;
    }

    private void row(int slot, int address, MeshPacket packet) {
        int[] rows = this.rows, starts = packet.starts;
        int o = FIRST + slot * ROW, kind = WHOLE;
        if (starts != null) {
            kind = starts[QuadFacing.COUNT] == starts[2 * QuadFacing.COUNT] ? FULL : BOTH;
            if (starts[0] != 0 || packet.quads > 65535) kind = LONG;
            int empty = 0;
            for (int run = 0; run < 2 * QuadFacing.COUNT; run++) if (starts[run] == starts[run + 1]) empty |= 1 << run;
            for (int run = 0; run < 2 * QuadFacing.COUNT; run += 2)
                rows[o + RUNS + (run >> 1)] = starts[run] | starts[run + 1] << 16;
            rows[o + EMPTY] = starts[2 * QuadFacing.COUNT] | empty << 16;
        }
        long box = packBox(packet.box) | (long) kind << 32 + KIND;
        rows[o] = atX[slot];
        rows[o + 1] = atY[slot];
        rows[o + 2] = atZ[slot];
        rows[o + AT] = address | packet.flags;
        rows[o + BOX] = (int) box;
        rows[o + BOX + 1] = (int) (box >>> 32);
        rows[o + QUADS] = packet.quads;
    }

    // ---- Another thread may search and read this for the current frame.

    private Runnable wait;
    /** Until {@code wait} has run, another thread owns all of this. */
    public void busy(Runnable wait) {
        this.wait = wait;
    }
    /** Take it back. */
    public void settle() {
        var w = wait;
        if (w == null) return;
        wait = null;
        w.run();
    }
    /** Lowest column of the grid, and its size. */
    public int firstX() {
        return firstX;
    }

    public int firstZ() {
        return firstZ;
    }

    public int width() {
        return nx;
    }

    // ---- Search.

    private final Matrix4f base = new Matrix4f();
    private static final TilePos cell = new TilePos();

    /** Find what the next terrain pass shows, using the matrices it will be drawn with. */
    public void look(World world, double x, double y, double z) {
        GLRenderer.viewM4f().mul(GLRenderer.modelM4f(), base);
        update(GLRenderer.projectionM4f(), base, x, y, z, buried(world, x, y, z));
    }

    // Walls only hide what is behind them from an eye outside of them.
    public static boolean buried(World world, double x, double y, double z) {
        final double r = 0.1;
        int x1 = (int) Math.floor(x + r), y1 = (int) Math.floor(y + r), z1 = (int) Math.floor(z + r);
        for (int i = (int) Math.floor(x - r); i <= x1; i++)
            for (int j = (int) Math.floor(y - r); j <= y1; j++)
                for (int k = (int) Math.floor(z - r); k <= z1; k++)
                    if (j >= 0 && j < 256 && world.isBlockLoaded(cell.set(i, j, k)) && world.isBlockOpaqueCube(cell))
                        return true;
        return false;
    }

    /**
     * Find what to draw.
     * @param projection of clip space with depth from -1 to 1
     * @param view applied to positions relative to x, y, z
     * @param x,y,z where the matrices' origin is
     * @param sealed the eye is inside a solid block, so walls hide nothing
     */
    public void update(Matrix4f projection, Matrix4f view, double x, double y, double z, boolean sealed) {
        if (columns.length == 0) return;
        projection.mul(view, clip);
        if (!stale
                && x == baseX
                && y == baseY
                && z == baseZ
                && clip.equals(last)
                && covered == !sealed
                && before == all) {
            reuses++;
            return;
        }
        searches++;
        stale = false;
        covered = !sealed;
        before = all;
        last.set(clip);
        baseX = x;
        baseY = y;
        baseZ = z;
        version++;
        // With perspective every line of sight passes through one point.
        oneEye = projection.m33() == 0
                && projection.m23() != 0
                && view.isAffine()
                && clip.isFinite()
                && view.determinant3x3() > 0;
        if (oneEye) {
            view.invertAffine(inverse).transform(eye.set(0, 0, 0, 1));
            eyeX = x + eye.x;
            eyeY = y + eye.y;
            eyeZ = z + eye.z;
        }
        frustum(x, y, z);
        count = solidCount = waterCount = 0;
        Arrays.fill(reach, 0);
        int cx = (int) Math.floor(eyeX / 16) - firstX, cz = (int) Math.floor(eyeZ / 16) - firstZ;
        int cy = Math.max(0, Math.min(ny - 1, (int) Math.floor(eyeY / 16) + 1));
        // BTA draws no faces towards the outside of the world, so from above the Nether's
        // roof one looks through it into the caves.
        ordered = oneEye && cx >= 0 && cx < nx && cz >= 0 && cz < nz;
        // Each step of the search leads away from the eye, and so does a line of sight.
        if (ordered) search(cx, cy, cz, SEARCH && !all && !sealed && cy > 0 && cy < ny - 1);
        else everything();
        if (looseCount != 0) strays();
    }

    private void frustum(double x, double y, double z) {
        float[] p = planes;
        Matrix4f m = clip;
        float[] ax = alongX, lowest = this.lowest, highest = this.highest;
        int nx = this.nx, top = ny - 1;
        // The eye's height in layers of nodes, which have an open one below the world.
        float level = (float) (y / 16 + 1);
        Arrays.fill(lowest, 0);
        Arrays.fill(highest, top);
        int upright = 0;
        for (int i = 0; i < 6; i++) {
            float s = (i & 1) == 0 ? 1 : -1;
            int row = i >> 1;
            p[4 * i] = m.m03() + s * (row == 0 ? m.m00() : row == 1 ? m.m01() : m.m02());
            p[4 * i + 1] = m.m13() + s * (row == 0 ? m.m10() : row == 1 ? m.m11() : m.m12());
            p[4 * i + 2] = m.m23() + s * (row == 0 ? m.m20() : row == 1 ? m.m21() : m.m22());
            p[4 * i + 3] = m.m33() + s * (row == 0 ? m.m30() : row == 1 ? m.m31() : m.m32());
            float b = p[4 * i + 1], scale = -1 / (16 * b);
            if (Math.abs(b) <= 1e-4f * (Math.abs(p[4 * i]) + Math.abs(p[4 * i + 2]))) {
                upright |= 1 << i;
                continue;
            }
            float reach = along(i, x);
            for (int k = 0; k < nz; k++) {
                float az = p[4 * i + 2] * (float) ((firstZ + k) * 16 - z) + reach;
                int at = k * nx;
                if (b > 0)
                    for (int n = 0; n < nx; n++)
                        lowest[at + n] = Math.max(lowest[at + n], (ax[n] + az) * scale + level - 0.001f);
                else
                    for (int n = 0; n < nx; n++)
                        highest[at + n] = Math.min(highest[at + n], (ax[n] + az) * scale + level + 0.001f);
            }
        }
        // The open layers have no outer bound.
        for (int n = 0; n < nx * nz; n++) {
            lowest[n] = Math.min(lowest[n], top);
            highest[n] = Math.max(highest[n], 0);
        }
        // Planes that hardly depend on the height take whole columns.
        for (int i = 0; i < 6; i++)
            if ((upright >> i & 1) != 0) {
                float reach = along(i, x) + Math.abs(p[4 * i + 1]) * (float) (Math.abs(y) + 16 * ny);
                for (int k = 0; k < nz; k++) {
                    float az = p[4 * i + 2] * (float) ((firstZ + k) * 16 - z) + reach;
                    for (int n = 0; n < nx; n++) if (ax[n] + az < 0) highest[k * nx + n] = -1;
                }
            }
    }

    /** Fills {@link #alongX} for a plane, and gives how far a section reaches beyond its lowest corner, with some slack. */
    private float along(int plane, double x) {
        float a = planes[4 * plane], b = planes[4 * plane + 1], c = planes[4 * plane + 2];
        for (int k = 0; k < nx; k++) alongX[k] = a * (float) ((firstX + k) * 16 - x);
        return 16 * (Math.max(a, 0) + Math.max(b, 0) + Math.max(c, 0))
                + 0.05f * (Math.abs(a) + Math.abs(b) + Math.abs(c))
                + planes[4 * plane + 3];
    }

    /** The layers of a grid column inside the frustum. */
    private int inside(int column) {
        float low = lowest[column];
        int from = (int) low, to = (int) highest[column];
        if (from < low) from++;
        return (1 << to + 1) - 1 & -1 << from;
    }

    /**
     * The search takes whole columns, from the eye's outwards, so everything nearer is known when a
     * column's turn comes. A line of sight never turns back, so it enters a column through one face along
     * each axis and leaves through the opposite ones, and within a column it only goes up or only down.
     */
    private void search(int cx, int cy, int cz, boolean solid) {
        int far = Math.max(cx, nx - 1 - cx) + Math.max(cz, nz - 1 - cz);
        for (int away = 0; away <= far; away++)
            for (int dx = Math.max(0, away - Math.max(cz, nz - 1 - cz)),
                            end = Math.min(away, Math.max(cx, nx - 1 - cx));
                    dx <= end;
                    dx++) {
                int dz = away - dx;
                if (cx + dx < nx) {
                    if (cz + dz < nz) column(cx + dx, cz + dz, dx, dz, cy, solid);
                    if (dz != 0 && cz - dz >= 0) column(cx + dx, cz - dz, dx, -dz, cy, solid);
                }
                if (dx != 0 && cx - dx >= 0) {
                    if (cz + dz < nz) column(cx - dx, cz + dz, -dx, dz, cy, solid);
                    if (dz != 0 && cz - dz >= 0) column(cx - dx, cz - dz, -dx, -dz, cy, solid);
                }
            }
        reached += count;
    }

    private void column(int x, int z, int dx, int dz, int cy, boolean solid) {
        int[] reach = this.reach;
        int column = z * nx + x,
                at = column * 3,
                alongX = reach[at],
                alongZ = reach[at + 1],
                eye = (dx | dz) == 0 ? 1 << cy : 0;
        if ((alongX | alongZ | eye) == 0) return;
        int inside = inside(column);
        alongX &= inside;
        alongZ &= inside;
        if ((alongX | alongZ | eye) == 0) return;
        tested++;
        char[] walls = this.walls;
        int o = stacks[column], open = solid ? 1 | 1 << ny - 1 : -1;
        // Faces are numbered as in Openings, in the order -X +X -Y +Y -Z +Z.
        int fromX = o + (dx > 0 ? 0 : 6), fromZ = o + (dz > 0 ? 24 : 30);
        // Upwards from the eye's layer, entered through the bottom, and the same downwards.
        int up = (alongX & (walls[fromX + 3] << 1 | open) | alongZ & (walls[fromZ + 3] << 1 | open) | eye) & -1 << cy;
        int down = (alongX & (walls[fromX + 2] << 1 | open) | alongZ & (walls[fromZ + 2] << 1 | open) | eye)
                & (2 << cy) - 1;
        up = up << 1 & inside;
        down = down >>> 1 & inside;
        // Added to the layers that let through, whatever enters carries on to the last one in a row.
        int pass = (walls[o + 15] << 1 | open) << 1 & inside & -2 << cy, next = up << 1 & pass;
        up |= (pass + next ^ pass | next) & pass;
        // There is no carrying downwards, so this goes in steps of 1, 2, 4, 8 and 16.
        pass = (walls[o + 20] << 1 | open) >>> 1 & inside & (1 << cy) - 1;
        down |= down >>> 1 & pass;
        pass &= pass >>> 1;
        down |= down >>> 2 & pass;
        pass &= pass >>> 2;
        down |= down >>> 4 & pass;
        pass &= pass >>> 4;
        down |= down >>> 8 & pass;
        pass &= pass >>> 8;
        down |= down >>> 16 & pass;
        int all = alongX | alongZ | up | down | eye;
        reach[at + 2] = all;
        if (dx <= 0 && x > 0) reach[at - 3] = leave(walls, o, fromX, fromZ, alongX, alongZ, up, down, 0, open) | eye;
        if (dx >= 0 && x < nx - 1)
            reach[at + 3] = leave(walls, o, fromX, fromZ, alongX, alongZ, up, down, 1, open) | eye;
        if (dz <= 0 && z > 0)
            reach[at - 3 * nx + 1] = leave(walls, o, fromX, fromZ, alongX, alongZ, up, down, 4, open) | eye;
        if (dz >= 0 && z < nz - 1)
            reach[at + 3 * nx + 1] = leave(walls, o, fromX, fromZ, alongX, alongZ, up, down, 5, open) | eye;
        list(column, o, all, cy);
    }

    private static int leave(
            char[] walls, int o, int fromX, int fromZ, int alongX, int alongZ, int up, int down, int face, int open) {
        return alongX & (walls[fromX + face] << 1 | open)
                | alongZ & (walls[fromZ + face] << 1 | open)
                | up & (walls[o + 12 + face] << 1 | open)
                | down & (walls[o + 18 + face] << 1 | open);
    }

    /** Adds what there is to draw in these layers, from the eye's upwards, and then downwards. */
    private void list(int column, int o, int layers, int cy) {
        int sections = layers >>> 1, upper = -1 << Math.max(0, cy - 1), slot = columns[column];
        int any = sections & walls[o + ANY];
        if (any == 0) return;
        count = list(visible, count, slot, any, upper);
        solidCount = list(visibleSolid, solidCount, slot, any & walls[o + SOLID], upper);
        int water = any & walls[o + WATER];
        if (water != 0) waterCount = list(visibleWater, waterCount, slot, water, upper);
    }

    private int list(int[] to, int n, int slot, int sections, int upper) {
        for (int m = sections & upper; m != 0; m &= m - 1) to[n++] = slot + Integer.numberOfTrailingZeros(m) * xs;
        for (int m = sections & ~upper; m != 0; ) {
            int y = 31 - Integer.numberOfLeadingZeros(m);
            to[n++] = slot + y * xs;
            m ^= 1 << y;
        }
        return n;
    }

    private void everything() {
        for (int column = 0; column < nx * nz; column++) {
            int layers = inside(column);
            reach[column * 3 + 2] = layers;
            list(column, stacks[column], layers, 0);
        }
    }

    /** Sections with geometry outside their own cube, which the search does not account for. */
    private void strays() {
        for (int i = 0; i < looseCount * 4; i += 4) {
            int slot = loose[i], sx = loose[i + 1], sy = loose[i + 2], sz = loose[i + 3];
            int gx = (sx >> 4) - firstX, gy = (sy >> 4) + 1, gz = (sz >> 4) - firstZ;
            if (gx >= 0
                    && gx < nx
                    && gy >= 1
                    && gy < ny - 1
                    && gz >= 0
                    && gz < nz
                    && (reach[(gz * nx + gx) * 3 + 2] >>> gy & 1) != 0) continue;
            // BTA allows for six blocks on every side.
            if (hits(sx - 6, sy - 6, sz - 6, sx + 22, sy + 22, sz + 22)) {
                visible[count++] = slot;
                if (parts[slot * 2] != null) visibleSolid[solidCount++] = slot;
                if (parts[slot * 2 + 1] != null) visibleWater[waterCount++] = slot;
            }
        }
    }

    private boolean hits(double x0, double y0, double z0, double x1, double y1, double z1) {
        float[] p = planes;
        for (int i = 0; i < 24; i += 4) {
            float a = p[i], b = p[i + 1], c = p[i + 2];
            if (a * (float) ((a > 0 ? x1 : x0) - baseX)
                            + b * (float) ((b > 0 ? y1 : y0) - baseY)
                            + c * (float) ((c > 0 ? z1 : z0) - baseZ)
                            + p[i + 3]
                    < 0) return false;
        }
        return true;
    }

    /** Whether any section that this box touches was reached. True outside the grid. */
    public boolean sees(double x0, double y0, double z0, double x1, double y1, double z1) {
        if (columns.length == 0 || !SEARCH) return true;
        int ax = ((int) Math.floor(x0) >> 4) - firstX, bx = ((int) Math.floor(x1) >> 4) - firstX;
        int az = ((int) Math.floor(z0) >> 4) - firstZ, bz = ((int) Math.floor(z1) >> 4) - firstZ;
        if (ax < 0 || az < 0 || bx >= nx || bz >= nz) return true;
        int ay = Math.max(0, Math.min(ny - 1, ((int) Math.floor(y0) >> 4) + 1)),
                by = Math.max(0, Math.min(ny - 1, ((int) Math.floor(y1) >> 4) + 1));
        if ((bx - ax) * (by - ay) * (bz - az) > 64) return true;
        int layers = (2 << by) - (1 << ay);
        for (int z = az; z <= bz; z++)
            for (int x = ax; x <= bx; x++) if ((reach[(z * nx + x) * 3 + 2] & layers) != 0) return true;
        return false;
    }

    public String stats() {
        return " searches=" + searches + " view_reuses=" + reuses + " reached="
                + (searches == 0 ? 0 : reached / searches)
                + " tested=" + (searches == 0 ? 0 : tested / searches) + " sections="
                + Arrays.stream(address).filter(a -> a >= 0).count()
                + " loose=" + looseCount;
    }
}
