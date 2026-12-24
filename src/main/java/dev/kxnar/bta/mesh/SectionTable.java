package dev.kxnar.bta.mesh;

/**
 * Where each section is, and what it takes to draw its solid quads.
 *
 * <p>This is one int array instead of an array of objects because reading it is the slowest part of making the list of
 * draws. Memory arrives in lines of 64 bytes, so all facts about a section are packed into exactly one line.
 */
public final class SectionTable {
    private static final int INTS_PER_SECTION = 16;
    /**
     * Unused ints at the start. Java puts a 16 byte header before the first int of an array, which would leave every
     * section straddling two cache lines. 16 + 12 * 4 = 64, and we are back in line. Yes, this is padding for a header you
     * cannot even fucking see.
     */
    private static final int PADDING = 12;

    // The ints of a section.
    private static final int X = 0, Y = 1, Z = 2, ADDRESS = 3;
    private static final int BOUNDS_LOW = 4, BOUNDS_HIGH = 5;
    private static final int QUADS = 6;
    /** Seven ints with the first quad of two runs each: the even run in the lower 16 bits, the odd one in the upper. */
    private static final int STARTS = 7;
    /**
     * Bits 0 to 15 are the end of the last run. Bits 16 to 29 say which of the 14 runs are empty. Bit 31 is
     * {@link #SORTED}. It is also the sign bit, so a sorted section has a negative number here.
     */
    private static final int LAST = 14;

    private static final int EMPTY_SHIFT = 16;
    private static final int SORTED = 1 << 31;
    private static final int MAX_SORTED_QUADS = 0xffff;

    private final int[] ints;

    SectionTable(int slots) {
        ints = new int[PADDING + slots * INTS_PER_SECTION];
    }

    void setPosition(int slot, int x, int y, int z) {
        int row = PADDING + slot * INTS_PER_SECTION;
        ints[row + X] = x;
        ints[row + Y] = y;
        ints[row + Z] = z;
    }

    void setSolid(int slot, int address, MeshPacket packet) {
        int row = PADDING + slot * INTS_PER_SECTION;
        ints[row + ADDRESS] = address;
        ints[row + BOUNDS_LOW] = (int) packet.bounds;
        ints[row + BOUNDS_HIGH] = (int) (packet.bounds >>> 32);
        ints[row + QUADS] = packet.quads;
        ints[row + LAST] = 0;
        int[] starts = packet.starts;
        if (starts == null || packet.quads > MAX_SORTED_QUADS) return;
        int empty = 0;
        for (int run = 0; run < MeshPacket.RUNS; run++) if (starts[run] == starts[run + 1]) empty |= 1 << run;
        for (int run = 0; run < MeshPacket.RUNS; run += 2) {
            ints[row + STARTS + run / 2] = starts[run] | starts[run + 1] << 16;
        }
        ints[row + LAST] = starts[MeshPacket.RUNS] | empty << EMPTY_SHIFT | SORTED;
    }

    public int x(int slot) {
        return ints[PADDING + slot * INTS_PER_SECTION + X];
    }

    public int y(int slot) {
        return ints[PADDING + slot * INTS_PER_SECTION + Y];
    }

    public int z(int slot) {
        return ints[PADDING + slot * INTS_PER_SECTION + Z];
    }

    /** Where the renderer has put the mesh, in units of 16 bytes. */
    public int address(int slot) {
        return ints[PADDING + slot * INTS_PER_SECTION + ADDRESS];
    }

    /** See {@link MeshBounds}. */
    public long bounds(int slot) {
        int row = PADDING + slot * INTS_PER_SECTION;
        return ints[row + BOUNDS_LOW] & 0xffffffffL | (long) ints[row + BOUNDS_HIGH] << 32;
    }

    public int quads(int slot) {
        return ints[PADDING + slot * INTS_PER_SECTION + QUADS];
    }

    /** If not, there are no runs and the quads have to be drawn all at once. */
    public boolean isSorted(int slot) {
        return ints[PADDING + slot * INTS_PER_SECTION + LAST] < 0;
    }

    /** Bit i says that run i is empty. */
    public int emptyRuns(int slot) {
        return ints[PADDING + slot * INTS_PER_SECTION + LAST] >>> EMPTY_SHIFT & (1 << MeshPacket.RUNS) - 1;
    }

    /** The first quad of a run. A run ends where the next one starts, and {@link MeshPacket#RUNS} gives the end of the last. */
    public int start(int slot, int run) {
        int pair = ints[PADDING + slot * INTS_PER_SECTION + STARTS + (run >> 1)];
        boolean isEven = (run & 1) == 0;
        return isEven ? pair & 0xffff : pair >>> 16;
    }
}
