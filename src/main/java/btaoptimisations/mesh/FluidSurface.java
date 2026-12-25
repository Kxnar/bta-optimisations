package btaoptimisations.mesh;

import btaoptimisations.startup.Audit;
import btaoptimisations.world.BlockCells;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogicFluid;
import net.minecraft.core.block.BlockLogicFluidFlowing;
import net.minecraft.core.block.BlockLogicFluidStill;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;

/**
 * The surface of the block of water or lava that is being drawn. BTA works out the height of each corner twice, and the
 * light of the neighbours up to four times. This remembers both until the block is done.
 */
public final class FluidSurface {
    /** The copy of the world that a section is built from. Each has its own surface, so threads do not share one. */
    public interface Owner {
        FluidSurface btaopt$fluidSurface();
    }

    /** Null while no fluid is being drawn. */
    private BlockLogicFluid fluid;

    private int x, y, z;
    /** Of the corners at (x, z), (x + 1, z), (x, z + 1) and (x + 1, z + 1): bit 0 of the index is x, bit 1 is z. */
    private final float[] heights = new float[4];
    /** Of the 3 x 3 blocks above, row by row from the north-west. */
    private final byte[] light = new byte[9];
    /** Bit i says that {@code light[i]} has been filled in. */
    private int knownLight;

    public void begin(BlockLogicFluid fluid, Block<?> block, ChunkCache world, TilePosc pos) {
        x = pos.x();
        y = pos.y();
        z = pos.z();
        knownLight = 0;
        if (!measureOpenFluid(fluid, block, world, pos)) {
            var corner = new TilePos();
            for (int i = 0; i < 4; i++) heights[i] = fluid.getFluidHeight(world, pos.add(i & 1, 0, i >> 1, corner));
        }
        this.fluid = fluid;
    }

    public void end() {
        fluid = null;
    }

    /**
     * The usual case: all nine blocks around are the same fluid with air above, as in a lake. BTA looks at up to three
     * properties of four blocks for each corner, and we look at each block once.
     */
    private boolean measureOpenFluid(BlockLogicFluid fluid, Block<?> block, ChunkCache world, TilePosc pos) {
        if (fluid.getClass() != BlockLogicFluidFlowing.class && fluid.getClass() != BlockLogicFluidStill.class)
            return false;
        // All nine blocks must be in the same column of chunks.
        int insideX = x & 15, insideZ = z & 15;
        if (insideX == 0 || insideX == 15 || insideZ == 0 || insideZ == 15) return false;
        if (y < 0 || y + 1 >= world.getHeightBlocks() || !world.isChunkLoaded(pos)) return false;
        Chunk column = world.getChunk(pos);
        if (column.getClass() != Chunk.class) return false;

        int id = block.id();
        for (int blockZ = z - 1; blockZ <= z + 1; blockZ++)
            for (int blockX = x - 1; blockX <= x + 1; blockX++)
                if (BlockCells.id(column, blockX, y, blockZ) != id || BlockCells.id(column, blockX, y + 1, blockZ) != 0)
                    return false;
        for (int i = 0; i < 4; i++) {
            int east = x + (i & 1), south = z + (i >> 1);
            heights[i] = cornerHeight(
                    BlockCells.data(column, east - 1, y, south - 1),
                    BlockCells.data(column, east, y, south - 1),
                    BlockCells.data(column, east - 1, y, south),
                    BlockCells.data(column, east, y, south));
        }
        return true;
    }

    /** What {@code getFluidHeight} returns where four blocks of the same fluid meet, from their block data. */
    static float cornerHeight(int a, int b, int c, int d) {
        int weight = weight(a) + weight(b) + weight(c) + weight(d);
        // BTA adds these up as floats. Up to the division that is exact, so ints and any order give the same result.
        int eighths = weight(a) * depth(a) + weight(b) * depth(b) + weight(c) * depth(c) + weight(d) * depth(d);
        return Math.max(1 - eighths * 0.125f / weight, 0.015f);
    }

    /** Sources (0) and falling fluid (8 to 15) count eleven times as much as flowing fluid. */
    private static int weight(int data) {
        return depth(data) == 1 ? 11 : 1;
    }

    /** How far below the top of the block the fluid is, in eighths of a block. */
    private static int depth(int data) {
        return (data & 15) >= 8 ? 1 : (data & 15) + 1;
    }

    /** The same as {@code fluid.getFluidHeight(world, corner)}. */
    public float height(BlockLogicFluid fluid, WorldSource world, TilePosc corner) {
        int east = corner.x() - x, south = corner.z() - z;
        boolean isOurs = fluid == this.fluid && corner.y() == y && (east | 1) == 1 && (south | 1) == 1;
        if (!isOurs) return fluid.getFluidHeight(world, corner);
        float height = heights[south * 2 + east];
        if (Audit.ON) Audit.check("heights of fluids", height == fluid.getFluidHeight(world, corner));
        return height;
    }

    /** The same as {@code block.getLightIndex(world, pos)}. */
    public byte light(Block<?> block, WorldSource world, TilePosc pos) {
        int column = pos.x() - x + 1, row = pos.z() - z + 1;
        boolean isOurs = fluid != null
                && block.getLogic() == fluid
                && pos.y() == y + 1
                && column >= 0
                && column < 3
                && row >= 0
                && row < 3;
        if (!isOurs) return block.getLightIndex(world, pos);
        int i = row * 3 + column;
        if ((knownLight & 1 << i) == 0) {
            light[i] = block.getLightIndex(world, pos);
            knownLight |= 1 << i;
        } else if (Audit.ON) Audit.check("light on fluids", light[i] == block.getLightIndex(world, pos));
        return light[i];
    }
}
