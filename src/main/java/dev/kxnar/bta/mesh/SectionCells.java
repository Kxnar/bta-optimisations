package dev.kxnar.bta.mesh;

import dev.kxnar.bta.world.BlockCells;
import java.util.Arrays;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.TilePos;

/**
 * A copy of the blocks and the light of one section and one more cell on each side, which is all that its mesh depends
 * on. BTA looks up each cell in the world again whenever it needs one, several times for each face.
 *
 * <p>The copy has 18 x 18 x 18 cells. A step of 1 leads to the next cell along x, {@link #Z} along z and {@link #Y}
 * along y. Cell (0, 0, 0) of the section itself is at 1 + Z + Y. Each thread has its own copy.
 */
final class SectionCells {
    static final int WIDTH = 18, Z = WIDTH, Y = WIDTH * WIDTH, COUNT = WIDTH * WIDTH * WIDTH;

    private static final short[] NO_BLOCKS = new short[4096];
    private static final byte[] NO_LIGHT = new byte[4096];

    /** Block ids. */
    final short[] ids = new short[COUNT];
    /** The bits that {@link BlockFacts} has for neighbours. */
    final byte[] bits = new byte[COUNT];

    private final byte[] savedLight = new byte[COUNT], shownLight = new byte[COUNT];
    /** The light that a face touching the cell gets, as BTA packs it: the sky's in the upper four bits. */
    byte[] light;

    /** By block id. */
    BlockFacts[] facts;
    /** The lowest block of the section. */
    int x, y, z;
    /** All {@link #bits} of the cells together. */
    private int allBits;

    // ---- What there is to draw, from survey().

    private int passes;
    private boolean needsGameThread;
    private final short[] blockEntities = new short[4096];
    private int blockEntityCount;
    private final SectionOpenings.Search openings = new SectionOpenings.Search();
    private int walls;

    /** Looks through the blocks of the section, without copying anything yet. Everything below is about the last one. */
    void survey(ChunkSection section) {
        facts = BlockFacts.table();
        passes = blockEntityCount = walls = 0;
        needsGameThread = false;
        short[] blocks = section.blocks;
        if (blocks == null) return;

        int id = -1;
        BlockFacts block = null;
        for (int row = 0; row < 256; row++) {
            int clear = 0;
            for (int column = 0; column < 16; column++) {
                int cell = row << 4 | column, next = blocks[cell] & BlockCells.ID_MASK;
                // Most blocks are the same as the one before.
                if (next != id) {
                    id = next;
                    block = facts[id];
                    if (block.pass != BlockFacts.NO_PASS) passes |= 1 << block.pass;
                    needsGameThread |= block.needsGameThread;
                }
                if (block.isBlockEntity) blockEntities[blockEntityCount++] = (short) cell;
                if ((block.neighbourBits & BlockFacts.WALL) == 0) clear |= 1 << column;
            }
            openings.clear[row] = clear;
            walls += 16 - Integer.bitCount(clear);
        }
    }

    boolean needsGameThread() {
        return needsGameThread;
    }

    /** Whether this pass of BTA, or any, has something to draw. */
    boolean hasPass(int pass) {
        return (passes & 1 << pass) != 0;
    }

    boolean isEmpty() {
        return passes == 0;
    }

    /** Where in the section they are, as {@link BlockCells#index} counts, or null if there are none. */
    short[] blockEntities() {
        return blockEntityCount == 0 ? null : Arrays.copyOf(blockEntities, blockEntityCount);
    }

    /** See {@link SectionOpenings}. Works only once after each survey. */
    long openings() {
        return walls == 0 ? SectionOpenings.ALL : openings.run(walls);
    }

    // ---- Copying.

    /**
     * @param near the nine columns around the section, by z and then x
     * @param x,y,z the lowest block of the section
     */
    void load(Chunk[] near, ChunkCache world, int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
        allBits = 0;
        int height = y >> 4;
        for (int side = 0; side < 27; side++) {
            int dx = side % 3 - 1, dz = side / 3 % 3 - 1, dy = side / 9 - 1;
            if (height + dy < 0 || height + dy > 15) continue;
            copy(near[side % 9].getSection(height + dy), dx, dy, dz);
        }
        if (height == 0) fillOutside(0, Y);
        if (height == 15) fillOutside(17 * Y, 16 * Y);

        light = savedLight;
        if ((allBits & BlockFacts.LIT_BY_NEIGHBOURS) != 0) lightByNeighbours(world);
    }

    /** Copies the cells we need of one of the 27 sections, which is at (dx, dy, dz) from the one in the middle. */
    private void copy(ChunkSection section, int dx, int dy, int dz) {
        short[] blocks = section.blocks == null ? NO_BLOCKS : section.blocks;
        byte[] lights = section.lightData == null ? NO_LIGHT : section.lightData;
        int startX = first(dx), length = last(dx) - startX + 1;
        for (int cellY = first(dy); cellY <= last(dy); cellY++) {
            for (int cellZ = first(dz); cellZ <= last(dz); cellZ++) {
                int from = BlockCells.index(startX - 1, cellY - 1, cellZ - 1);
                int to = cellY * Y + cellZ * Z + startX;
                for (int i = 0; i < length; i++) {
                    int id = blocks[from + i] & BlockCells.ID_MASK;
                    byte neighbour = facts[id].neighbourBits;
                    ids[to + i] = (short) id;
                    bits[to + i] = neighbour;
                    savedLight[to + i] = lights[from + i];
                    allBits |= neighbour;
                }
            }
        }
    }

    /** Which of our cells along one axis are in the section before ours (-1), in ours (0) or in the one after it (1). */
    private static int first(int side) {
        return side < 0 ? 0 : side == 0 ? 1 : 17;
    }

    private static int last(int side) {
        return side < 0 ? 0 : side == 0 ? 16 : 17;
    }

    /**
     * Above and below the world BTA finds air, with the brightest of the default light and the light around the cell.
     *
     * @param layer the first cell of the layer outside
     * @param inside the first cell of the layer next to it
     */
    private void fillOutside(int layer, int inside) {
        Arrays.fill(ids, layer, layer + Y, (short) 0);
        Arrays.fill(bits, layer, layer + Y, facts[0].neighbourBits);
        for (int i = 0; i < Y; i++) {
            savedLight[layer + i] = LightIndexHelper.max(LightLayer.DEFAULT_LIGHT_INDEX, savedLight[inside + i]);
        }
    }

    private void lightByNeighbours(ChunkCache world) {
        System.arraycopy(savedLight, 0, shownLight, 0, COUNT);
        for (int cell = 0; cell < COUNT; cell++) {
            if ((bits[cell] & BlockFacts.LIT_BY_NEIGHBOURS) != 0) shownLight[cell] = brightestAround(cell, world);
        }
        light = shownLight;
    }

    private byte brightestAround(int cell, ChunkCache world) {
        int cellX = cell % Z, cellY = cell / Y, cellZ = cell % Y / Z, height = y + cellY - 1;
        // We have no copy of the cells next to the outermost ones, and there are special rules at the ends of the
        // world.
        if (isOutermost(cellX) || isOutermost(cellY) || isOutermost(cellZ) || height == 0 || height == 255)
            return world.getLightIndex(new TilePos(x + cellX - 1, height, z + cellZ - 1), 0);
        byte result = savedLight[cell];
        result = LightIndexHelper.max(result, savedLight[cell + 1]);
        result = LightIndexHelper.max(result, savedLight[cell - 1]);
        result = LightIndexHelper.max(result, savedLight[cell + Z]);
        result = LightIndexHelper.max(result, savedLight[cell - Z]);
        result = LightIndexHelper.max(result, savedLight[cell + Y]);
        return LightIndexHelper.max(result, savedLight[cell - Y]);
    }

    private static boolean isOutermost(int coordinate) {
        return coordinate == 0 || coordinate == WIDTH - 1;
    }

    // ---- Questions about a cell.

    /** The cell of a block in the section, or of one next to the section. */
    int cell(int blockX, int blockY, int blockZ) {
        return (blockY - y + 1) * Y + (blockZ - z + 1) * Z + blockX - x + 1;
    }

    boolean isSolid(int cell) {
        return (bits[cell] & BlockFacts.SOLID) != 0;
    }

    boolean isOpaque(int cell) {
        return (bits[cell] & BlockFacts.OPAQUE) != 0;
    }

    /** Whether BTA's model would not draw anything, because opaque blocks are on all six sides. */
    boolean isBuried(int cell) {
        return facts[ids[cell]].canBeBuried
                && (bits[cell - 1]
                                & bits[cell + 1]
                                & bits[cell - Z]
                                & bits[cell + Z]
                                & bits[cell - Y]
                                & bits[cell + Y]
                                & BlockFacts.OPAQUE)
                        != 0;
    }

    /** Whether this is a fluid that has more of itself above it, and that or a full block on every other side. */
    boolean isInsideFluid(int cell) {
        var fluid = facts[ids[cell]];
        return fluid.isFluid()
                && fluid.continuesIn(facts[ids[cell + Y]])
                && fluid.isClosedBy(facts[ids[cell - Y]])
                && fluid.isClosedBy(facts[ids[cell - 1]])
                && fluid.isClosedBy(facts[ids[cell + 1]])
                && fluid.isClosedBy(facts[ids[cell - Z]])
                && fluid.isClosedBy(facts[ids[cell + Z]]);
    }

    /** Whether the light and the faces of a block follow BTA's rules, as far as its 26 neighbours are concerned. */
    boolean hasKnownNeighbours(int cell) {
        if ((allBits & BlockFacts.UNKNOWN) == 0) return true;
        for (int dy = -Y; dy <= Y; dy += Y) {
            for (int dz = -Z; dz <= Z; dz += Z) {
                for (int dx = -1; dx <= 1; dx++) {
                    if ((bits[cell + dy + dz + dx] & BlockFacts.UNKNOWN) != 0) return false;
                }
            }
        }
        return true;
    }
}
