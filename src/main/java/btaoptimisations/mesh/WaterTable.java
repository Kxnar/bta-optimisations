package btaoptimisations.mesh;

/**
 * What it takes to draw the water of each section, for the same reason and in the same way as in {@link SectionTable}. Two
 * sections share a cache line. Only for sections that have water, all others contain whatever was there before.
 */
public final class WaterTable {
    private static final int INTS_PER_SECTION = 8;
    private static final int X = 0, Y = 1, Z = 2, ADDRESS = 3, BOUNDS_LOW = 4, BOUNDS_HIGH = 5, QUADS = 6, FLAT = 7;

    private final int[] ints;

    WaterTable(int slots) {
        ints = new int[SectionTable.PADDING + slots * INTS_PER_SECTION];
    }

    private static int row(int slot) {
        return SectionTable.PADDING + slot * INTS_PER_SECTION;
    }

    void set(int slot, int x, int y, int z, int address, MeshPacket packet) {
        int row = row(slot);
        ints[row + X] = x;
        ints[row + Y] = y;
        ints[row + Z] = z;
        ints[row + ADDRESS] = address;
        ints[row + BOUNDS_LOW] = (int) packet.bounds;
        ints[row + BOUNDS_HIGH] = (int) (packet.bounds >>> 32);
        ints[row + QUADS] = packet.quads;
        ints[row + FLAT] = packet.flat ? 1 : 0;
    }

    public int x(int slot) {
        return ints[row(slot) + X];
    }

    public int y(int slot) {
        return ints[row(slot) + Y];
    }

    public int z(int slot) {
        return ints[row(slot) + Z];
    }

    /** Where the renderer has put the mesh, in units of 16 bytes. */
    public int address(int slot) {
        return ints[row(slot) + ADDRESS];
    }

    /** See {@link MeshBounds}. */
    public long bounds(int slot) {
        int row = row(slot);
        return ints[row + BOUNDS_LOW] & 0xffffffffL | (long) ints[row + BOUNDS_HIGH] << 32;
    }

    public int quads(int slot) {
        return ints[row(slot) + QUADS];
    }

    /** See {@link MeshPacket#flat}. */
    public boolean isFlat(int slot) {
        return ints[row(slot) + FLAT] != 0;
    }
}
