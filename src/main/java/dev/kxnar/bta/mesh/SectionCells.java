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
 * A copy of the blocks and light of one section, plus one more cell on each side. A mesh depends on nothing else, and
 * reading a copy is much faster than asking the world several times for each face as BTA does. Each thread has its own.
 *
 * <p>The copy has 18 x 18 x 18 cells in one array. To get to a neighbour, add 1 for x, {@link #NEXT_Z} for z or
 * {@link #NEXT_Y} for y. Block (0, 0, 0) of the section is at 1 + NEXT_Z + NEXT_Y, because of the extra cells.
 */
final class SectionCells {
    static final int WIDTH = 18, NEXT_Z = WIDTH, NEXT_Y = WIDTH * WIDTH, COUNT = WIDTH * WIDTH * WIDTH;

    private static final short[] NO_BLOCKS = new short[4096];
    private static final byte[] NO_LIGHT = new byte[4096];

    final short[] ids = new short[COUNT];
    /** {@link BlockFacts#neighbourBits} of each cell. */
    final byte[] bits = new byte[COUNT];

    private final byte[] savedLight = new byte[COUNT], shownLight = new byte[COUNT];
    /** The light that a face touching the cell gets. As in BTA, the upper four bits are for the sky. */
    byte[] light;

    /** By block id. */
    BlockFacts[] facts;
    /** The lowest block of the section. */
    int x, y, z;
    /** The {@link #bits} of all cells joined with {@code |}, to find out at once that nothing has one of them. */
    private int combinedBits;

    // ---- What there is to draw, from survey().

    private int passes;
    private boolean needsGameThread;
    private final short[] blockEntities = new short[4096];
    private int blockEntityCount;
    private final SectionOpenings.Search openings =
            VisibleSections.NEEDS_OPENINGS ? new SectionOpenings.Search() : null;
    private final TilePos lightQuery = new TilePos();
    private int walls;

    /** Copies the centre of the section and decides whether we need its neighbours. */
    void survey(ChunkSection section) {
        facts = BlockFacts.table();
        passes = blockEntityCount = walls = 0;
        needsGameThread = false;
        short[] blocks = section.blocks;
        if (blocks == null) return;

        byte[] lights = section.lightData == null ? NO_LIGHT : section.lightData;
        int id = -1, combined = 0;
        BlockFacts block = null;
        for (int row = 0; row < 256; row++) {
            int clear = 0;
            int to = ((row >> 4) + 1) * NEXT_Y + ((row & 15) + 1) * NEXT_Z + 1;
            for (int column = 0; column < 16; column++) {
                int cell = row << 4 | column, next = blocks[cell] & BlockCells.ID_MASK;
                // Most blocks are the same as the one before.
                if (next != id) {
                    id = next;
                    block = facts[id];
                    combined |= block.neighbourBits;
                    if (block.pass != BlockFacts.NO_PASS) passes |= 1 << block.pass;
                    needsGameThread |= block.needsGameThread;
                }
                ids[to + column] = (short) id;
                bits[to + column] = block.neighbourBits;
                savedLight[to + column] = lights[cell];
                if (block.isBlockEntity) blockEntities[blockEntityCount++] = (short) cell;
                if (VisibleSections.NEEDS_OPENINGS && (block.neighbourBits & BlockFacts.WALL) == 0)
                    clear |= 1 << column;
            }
            if (VisibleSections.NEEDS_OPENINGS) {
                openings.clear[row] = clear;
                walls += 16 - Integer.bitCount(clear);
            }
        }
        combinedBits = combined;
    }

    boolean needsGameThread() {
        return needsGameThread;
    }

    /** Whether one of BTA's two passes has something to draw. */
    boolean hasPass(int pass) {
        return (passes & 1 << pass) != 0;
    }

    boolean isEmpty() {
        return passes == 0;
    }

    /** As {@link BlockCells#index} counts, or null if there are none. */
    short[] blockEntities() {
        return blockEntityCount == 0 ? null : Arrays.copyOf(blockEntities, blockEntityCount);
    }

    /** See {@link SectionOpenings}. Works only once after each survey. */
    long openings() {
        return walls == 0 ? SectionOpenings.ALL : openings.run(walls);
    }

    // ---- Copying.

    /**
     * @param neighbours the nine columns around the section, by z and then x
     * @param x,y,z the lowest block of the section
     */
    void load(Chunk[] neighbours, ChunkCache world, int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
        int height = y >> 4;
        for (int side = 0; side < 27; side++) {
            // Counts from 0 to 26 with one digit of base 3 per axis, each from -1 to 1.
            int dx = side % 3 - 1, dz = side / 3 % 3 - 1, dy = side / 9 - 1;
            if (side == 13 || height + dy < 0 || height + dy > 15) continue;
            copy(neighbours[side % 9].getSection(height + dy), dx, dy, dz);
        }
        if (height == 0) fillOutside(0, NEXT_Y);
        if (height == 15) fillOutside(17 * NEXT_Y, 16 * NEXT_Y);

        light = savedLight;
        if ((combinedBits & BlockFacts.LIT_BY_NEIGHBOURS) != 0) lightByNeighbours(world);
    }

    /** Copies the cells we need from the section at (dx, dy, dz) from the one in the middle. */
    private void copy(ChunkSection section, int dx, int dy, int dz) {
        short[] blocks = section.blocks == null ? NO_BLOCKS : section.blocks;
        byte[] lights = section.lightData == null ? NO_LIGHT : section.lightData;
        int startX = firstCell(dx), length = lastCell(dx) - startX + 1;
        for (int cellY = firstCell(dy); cellY <= lastCell(dy); cellY++) {
            for (int cellZ = firstCell(dz); cellZ <= lastCell(dz); cellZ++) {
                int from = BlockCells.index(startX - 1, cellY - 1, cellZ - 1);
                int to = cellY * NEXT_Y + cellZ * NEXT_Z + startX;
                for (int i = 0; i < length; i++) {
                    int id = blocks[from + i] & BlockCells.ID_MASK;
                    byte neighbour = facts[id].neighbourBits;
                    ids[to + i] = (short) id;
                    bits[to + i] = neighbour;
                    savedLight[to + i] = lights[from + i];
                    combinedBits |= neighbour;
                }
            }
        }
    }

    /** Cell 0 belongs to the section before ours (-1), cells 1 to 16 to ours (0), and cell 17 to the one after it (1). */
    private static int firstCell(int side) {
        return side < 0 ? 0 : side == 0 ? 1 : 17;
    }

    private static int lastCell(int side) {
        return side < 0 ? 0 : side == 0 ? 16 : 17;
    }

    /**
     * Above and below the world BTA finds air, with the brightest of the default light and the light around the cell.
     *
     * @param layer the first cell of the layer outside
     * @param inside the first cell of the layer next to it
     */
    private void fillOutside(int layer, int inside) {
        Arrays.fill(ids, layer, layer + NEXT_Y, (short) 0);
        Arrays.fill(bits, layer, layer + NEXT_Y, facts[0].neighbourBits);
        for (int i = 0; i < NEXT_Y; i++) {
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
        int cellX = cell % NEXT_Z, cellY = cell / NEXT_Y, cellZ = cell % NEXT_Y / NEXT_Z, height = y + cellY - 1;
        // The outermost cells have no neighbours in the copy, and BTA has special rules at the ends of the world.
        if (isOutermost(cellX) || isOutermost(cellY) || isOutermost(cellZ) || height == 0 || height == 255)
            return world.getLightIndex(lightQuery.set(x + cellX - 1, height, z + cellZ - 1), 0);
        byte result = savedLight[cell];
        result = LightIndexHelper.max(result, savedLight[cell + 1]);
        result = LightIndexHelper.max(result, savedLight[cell - 1]);
        result = LightIndexHelper.max(result, savedLight[cell + NEXT_Z]);
        result = LightIndexHelper.max(result, savedLight[cell - NEXT_Z]);
        result = LightIndexHelper.max(result, savedLight[cell + NEXT_Y]);
        return LightIndexHelper.max(result, savedLight[cell - NEXT_Y]);
    }

    private static boolean isOutermost(int coordinate) {
        return coordinate == 0 || coordinate == WIDTH - 1;
    }

    // ---- Questions about a cell.

    /** @param blockX,blockY,blockZ a block in the section or right next to it */
    int cell(int blockX, int blockY, int blockZ) {
        return (blockY - y + 1) * NEXT_Y + (blockZ - z + 1) * NEXT_Z + blockX - x + 1;
    }

    boolean isSolid(int cell) {
        return (bits[cell] & BlockFacts.SOLID) != 0;
    }

    boolean isOpaque(int cell) {
        return (bits[cell] & BlockFacts.OPAQUE) != 0;
    }

    /** Whether BTA's model would draw nothing because all six neighbours are opaque. */
    boolean isBuried(int cell) {
        return facts[ids[cell]].canBeBuried
                && (bits[cell - 1]
                                & bits[cell + 1]
                                & bits[cell - NEXT_Z]
                                & bits[cell + NEXT_Z]
                                & bits[cell - NEXT_Y]
                                & bits[cell + NEXT_Y]
                                & BlockFacts.OPAQUE)
                        != 0;
    }

    /** Whether this is a fluid without any visible face: the same fluid is above it, and that or a full block all around. */
    boolean isInsideFluid(int cell) {
        var fluid = facts[ids[cell]];
        return fluid.isFluid()
                && fluid.continuesIn(facts[ids[cell + NEXT_Y]])
                && fluid.isClosedBy(facts[ids[cell - NEXT_Y]])
                && fluid.isClosedBy(facts[ids[cell - 1]])
                && fluid.isClosedBy(facts[ids[cell + 1]])
                && fluid.isClosedBy(facts[ids[cell - NEXT_Z]])
                && fluid.isClosedBy(facts[ids[cell + NEXT_Z]]);
    }

    /** Whether BTA's rules for light and faces apply, because none of the 26 neighbours is {@link BlockFacts#UNKNOWN}. */
    boolean hasKnownNeighbours(int cell) {
        if ((combinedBits & BlockFacts.UNKNOWN) == 0) return true;
        for (int dy = -NEXT_Y; dy <= NEXT_Y; dy += NEXT_Y) {
            for (int dz = -NEXT_Z; dz <= NEXT_Z; dz += NEXT_Z) {
                for (int dx = -1; dx <= 1; dx++) {
                    if ((bits[cell + dy + dz + dx] & BlockFacts.UNKNOWN) != 0) return false;
                }
            }
        }
        return true;
    }
}
