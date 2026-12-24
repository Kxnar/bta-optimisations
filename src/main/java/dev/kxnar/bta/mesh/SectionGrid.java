package dev.kxnar.bta.mesh;

import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.TilePosc;

/**
 * BTA's grid of sections around the player, taken as columns. BTA makes a new one for each world and render distance.
 *
 * <p>A column of chunks always has the same place in the grid: its coordinates modulo the size. So when the player moves,
 * only the columns at one edge change, and each of them takes the place of one that is now too far away.
 */
public final class SectionGrid {
    /** One section. BTA's ChunkRendererMultiDraw implements this. */
    public interface SectionRenderer {
        /** Has it draw this mesh from now on. */
        void btaopt$show(SectionMesh mesh, ChunkStreamer provider);

        /** Whether the camera can see it. */
        void btaopt$reveal(boolean visible);

        TilePosc btaopt$position();
    }

    /** Moving all sections at once would take 20 ms at render distance 24. */
    private static final int COLUMNS_RAISED_PER_FRAME = 48;

    /** The sections by z, y and x. An index is what we call a slot. */
    final ChunkRenderer[] sections;

    final int sizeX, sizeY, sizeZ;
    /** By z and x. */
    final MeshColumn[] columns;

    /** Columns with a lower index have all of their sections in place. */
    private int raised;

    SectionGrid(ChunkRenderer[] sections, int sizeX, int sizeY, int sizeZ) {
        this.sections = sections;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        columns = new MeshColumn[sizeX * sizeZ];
        for (int z = 0; z < sizeZ; z++) {
            for (int x = 0; x < sizeX; x++) {
                var column = columns[z * sizeX + x] = new MeshColumn((z * sizeY) * sizeX + x);
                followBta(column);
            }
        }
        seen = new int[sections.length];
        lastSeenIn = new int[sections.length];
        for (int slot = 0; slot < sections.length; slot++) view(slot).btaopt$reveal(false);
    }

    /** The column of chunks at x and z, or null if it is outside of the grid. */
    MeshColumn find(int x, int z) {
        var column = columns[Math.floorMod(z, sizeZ) * sizeX + Math.floorMod(x, sizeX)];
        return column.x == x && column.z == z ? column : null;
    }

    int slot(MeshColumn column, int y) {
        return column.lowestSlot + y * sizeX;
    }

    SectionRenderer view(int slot) {
        return (SectionRenderer) sections[slot];
    }

    /** One bit for each section of a column. */
    int allSections() {
        return (1 << sizeY) - 1;
    }

    /** The lowest chunk coordinates in the grid. */
    ChunkPos lowestCorner() {
        int x = Integer.MAX_VALUE, z = Integer.MAX_VALUE;
        for (var column : columns) {
            x = Math.min(x, column.x);
            z = Math.min(z, column.z);
        }
        return new ChunkPos(x, z);
    }

    // ---- Following the player.

    /**
     * BTA has moved some of its sections. This takes over where a column is now.
     *
     * @return whether it has moved
     */
    boolean followBta(MeshColumn column) {
        var position = view(column.lowestSlot).btaopt$position();
        int x = position.x() >> 4, z = position.z() >> 4;
        if (column.x == x && column.z == z) return false;
        column.x = x;
        column.z = z;
        return true;
    }

    /** With Vulkan, BTA only moves the lowest section of a column. The others are up to {@link #raise}. */
    void leaveBehind(int columnIndex) {
        // BTA also sorts a new grid, before we know about it. All columns of a new grid count as left behind.
        if (columnIndex < columns.length) columns[columnIndex].isLeftBehind = true;
        raised = 0;
    }

    /** Moves the sections of some columns. */
    void raiseSome() {
        int left = COLUMNS_RAISED_PER_FRAME;
        for (; raised < columns.length && left > 0; raised++) if (raise(columns[raised])) left--;
    }

    /** Moves all sections of a column to where the lowest one is. */
    boolean raise(MeshColumn column) {
        if (!column.isLeftBehind) return false;
        column.isLeftBehind = false;
        for (int y = 1; y < sizeY; y++) {
            var section = sections[slot(column, y)];
            section.reset();
            section.setPos(column.x << 4, y << 4, column.z << 4);
            section.setDirty(true);
        }
        return true;
    }

    // ---- What the camera sees, for BTA's own lists of draws.

    /** The slots that were visible last time. */
    private final int[] seen;

    private int seenCount;
    /** For each slot the number of the last update in which it was visible. */
    private final int[] lastSeenIn;

    private int updates;
    private long version = -1;

    void reveal(VisibleSections view) {
        if (version == view.version) return;
        version = view.version;
        updates++;
        var visible = view.visible;
        for (int i = 0; i < visible.count; i++) lastSeenIn[visible.slots[i]] = updates;
        for (int i = 0; i < seenCount; i++) {
            if (lastSeenIn[seen[i]] != updates) view(seen[i]).btaopt$reveal(false);
        }
        for (int i = 0; i < visible.count; i++) view(visible.slots[i]).btaopt$reveal(true);
        seenCount = visible.count;
        System.arraycopy(visible.slots, 0, seen, 0, seenCount);
    }
}
