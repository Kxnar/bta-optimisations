package dev.kxnar.bta.mesh;

/**
 * Where each section is, and what it takes to draw its solid quads.
 *
 * <p>The renderer reads this for some thousand sections in every frame, on a thread that slept until then. So most of it
 * comes from main memory, and making the list of draws takes as long as fetching this does. That is why everything about
 * a section is packed into 64 bytes next to each other, which is what the processor fetches at once.
 */
public final class SectionTable {
    /** Ints per section. */
    private static final int ROW = 16;
    /** An array has a header of 16 bytes. With this many unused ints, the first row begins 64 bytes after its start. */
    private static final int FIRST = 12;

    // What a row consists of.
    private static final int X = 0, Y = 1, Z = 2, ADDRESS = 3;
    private static final int BOUNDS_LOW = 4, BOUNDS_HIGH = 5;
    private static final int QUADS = 6;
    /** Two starts of runs in each int, 16 bits each. */
    private static final int STARTS = 7;
    /** Which runs are empty, from bit 16 up. The lower half is the end of the last run. */
    private static final int LAST = 14;

    private static final int EMPTY_SHIFT = 16;
    private static final int SORTED = 1 << 31;
    private static final int MOST_SORTED_QUADS = 0xffff;

    private final int[] cells;

    SectionTable(int slots) {
        cells = new int[FIRST + slots * ROW];
    }

    void setPosition(int slot, int x, int y, int z) {
        int row = FIRST + slot * ROW;
        cells[row + X] = x;
        cells[row + Y] = y;
        cells[row + Z] = z;
    }

    void setSolid(int slot, int address, MeshPacket packet) {
        int row = FIRST + slot * ROW;
        cells[row + ADDRESS] = address;
        cells[row + BOUNDS_LOW] = (int) packet.bounds;
        cells[row + BOUNDS_HIGH] = (int) (packet.bounds >>> 32);
        cells[row + QUADS] = packet.quads;
        cells[row + LAST] = 0;
        int[] starts = packet.starts;
        if (starts == null || packet.quads > MOST_SORTED_QUADS) return;
        int empty = 0;
        for (int run = 0; run < MeshPacket.RUNS; run++) if (starts[run] == starts[run + 1]) empty |= 1 << run;
        for (int run = 0; run < MeshPacket.RUNS; run += 2) {
            cells[row + STARTS + run / 2] = starts[run] | starts[run + 1] << 16;
        }
        cells[row + LAST] = starts[MeshPacket.RUNS] | empty << EMPTY_SHIFT | SORTED;
    }

    public int x(int slot) {
        return cells[FIRST + slot * ROW + X];
    }

    public int y(int slot) {
        return cells[FIRST + slot * ROW + Y];
    }

    public int z(int slot) {
        return cells[FIRST + slot * ROW + Z];
    }

    /** Where the renderer has put the packet. */
    public int address(int slot) {
        return cells[FIRST + slot * ROW + ADDRESS];
    }

    /** See {@link MeshBounds}. */
    public long bounds(int slot) {
        int row = FIRST + slot * ROW;
        return cells[row + BOUNDS_LOW] & 0xffffffffL | (long) cells[row + BOUNDS_HIGH] << 32;
    }

    public int quads(int slot) {
        return cells[FIRST + slot * ROW + QUADS];
    }

    /** Whether there are runs. Otherwise the quads have to be drawn all at once. */
    public boolean isSorted(int slot) {
        return cells[FIRST + slot * ROW + LAST] < 0;
    }

    /** One bit for each of the {@link MeshPacket#RUNS} that is empty. */
    public int emptyRuns(int slot) {
        return cells[FIRST + slot * ROW + LAST] >>> EMPTY_SHIFT & (1 << MeshPacket.RUNS) - 1;
    }

    /** The first quad of a run. The one behind the last run gives its end. */
    public int start(int slot, int run) {
        int pair = cells[FIRST + slot * ROW + STARTS + (run >> 1)];
        return (run & 1) == 0 ? pair & 0xffff : pair >>> 16;
    }
}
