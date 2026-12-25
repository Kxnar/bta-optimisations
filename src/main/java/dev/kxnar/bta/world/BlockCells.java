package dev.kxnar.bta.world;

/**
 * How {@code ChunkSection.blocks} is laid out: 16 x 16 x 16 cells, each a short with the block id in its low
 * bits. The array is null for a section of air.
 */
public final class BlockCells {
    private BlockCells() {}

    public static final int ID_BITS = 14;
    /** More than any id. Tables by id have this length, so a masked id is always a valid index. */
    public static final int ID_COUNT = 1 << ID_BITS;
    /** What to keep of a cell to get its block id. */
    public static final int ID_MASK = ID_COUNT - 1;

    /** Where a block is within its section. Coordinates in the world are fine. */
    public static int index(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }

    public static int id(short[] blocks, int index) {
        return blocks == null ? 0 : blocks[index] & ID_MASK;
    }
}
