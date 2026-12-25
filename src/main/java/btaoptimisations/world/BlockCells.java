package btaoptimisations.world;

import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkTilePos;

/**
 * How {@code ChunkSection.blocks} is laid out: 16 x 16 x 16 cells, each a short with the block id in its low
 * bits. The array is null for a section of air.
 */
public final class BlockCells {
    private BlockCells() {}

    public static final int ID_BITS = 14;
    /** More than any id. If a table has this length, {@code cell & ID_MASK} is always a valid index. */
    public static final int ID_COUNT = 1 << ID_BITS;
    /** {@code cell & ID_MASK} is the block id: the lowest 14 bits are 1, and {@code &} keeps only those. */
    public static final int ID_MASK = ID_COUNT - 1;

    /**
     * Where a block is in the arrays of its section. Takes coordinates in the world as well as in the section.
     *
     * <p>A section is 16 blocks wide, and {@code & 15} keeps the lowest four bits of a number, which is where in its section
     * it is: 35 & 15 = 3, and -1 & 15 = 15. The result is these three numbers of four bits next to each other, yyyyzzzzxxxx.
     * So adding 1 goes to the next block along x, adding 16 along z, and adding 256 goes up.
     */
    public static int index(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }

    public static int id(short[] blocks, int index) {
        return blocks == null ? 0 : blocks[index] & ID_MASK;
    }

    /** The block id at this place in the world, which has to be in this column. */
    public static int id(Chunk chunk, int x, int y, int z) {
        ChunkSection section = chunk.getSection(y >> 4);
        if (section.getClass() != ChunkSection.class) return chunk.getBlockID(x & 15, y, z & 15);
        return id(section.blocks, index(x, y, z));
    }

    /** The block data at this place in the world, which has to be in this column. */
    public static int data(Chunk chunk, int x, int y, int z) {
        ChunkSection section = chunk.getSection(y >> 4);
        if (section.getClass() != ChunkSection.class) return chunk.getBlockData(new ChunkTilePos(x & 15, y, z & 15));
        return section.blocks == null || section.data == null ? 0 : section.data.get(x & 15, y & 15, z & 15);
    }
}
