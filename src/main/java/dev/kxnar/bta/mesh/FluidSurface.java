package dev.kxnar.bta.mesh;

import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.world.BlockCells;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogicFluid;
import net.minecraft.core.block.BlockLogicFluidFlowing;
import net.minecraft.core.block.BlockLogicFluidStill;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.joml.Vector3d;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;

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

    private final TilePos corner = new TilePos();
    private final AABBd bounds = new AABBd(0, 0, 0, 1, 1, 1);
    private final Vector3d flow = new Vector3d();
    private boolean open;
    private double slope;
    /** Of the 3 x 3 blocks above, row by row from the north-west. */
    private final byte[] light = new byte[9];
    /** Bit i says that {@code light[i]} has been filled in. */
    private int knownLight;

    public void begin(BlockLogicFluid fluid, Block<?> block, ChunkCache world, TilePosc pos) {
        x = pos.x();
        y = pos.y();
        z = pos.z();
        knownLight = 0;
        open = measureOpenFluid(fluid, block, world, pos);
        if (!open) {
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
        int nw = BlockCells.data(column, x - 1, y, z - 1), n = BlockCells.data(column, x, y, z - 1);
        int ne = BlockCells.data(column, x + 1, y, z - 1), w = BlockCells.data(column, x - 1, y, z);
        int centre = BlockCells.data(column, x, y, z), e = BlockCells.data(column, x + 1, y, z);
        int sw = BlockCells.data(column, x - 1, y, z + 1), s = BlockCells.data(column, x, y, z + 1);
        int se = BlockCells.data(column, x + 1, y, z + 1);
        heights[0] = cornerHeight(nw, n, w, centre);
        heights[1] = cornerHeight(n, ne, centre, e);
        heights[2] = cornerHeight(w, centre, sw, s);
        heights[3] = cornerHeight(centre, e, s, se);
        // The centre's contribution to getFlow cancels when all four sides have the same material.
        slope = slopeOf(flow, w, n, e, s);
        return true;
    }

    /** Only the fluid model borrows this box, and only for the current block. */
    public AABBdc bounds(Block<?> block, WorldSource world, TilePosc pos) {
        if (block.getClass() != Block.class || !matches(block.getLogic(), pos))
            return block.getBoundsFromState(world, pos);
        // The order of the four additions is significant for shallow water.
        bounds.maxY = Math.max((heights[0] + heights[2] + heights[3] + heights[1]) / 4.0f, 0.2);
        if (Audit.ON) Audit.check("bounds of fluids", bounds.equals(block.getBoundsFromState(world, pos)));
        return bounds;
    }

    public double slope(BlockLogicFluid fluid, WorldSource world, TilePosc pos) {
        if (!open || !matches(fluid, pos)) return fluid.getSlopeAngle(world, pos);
        if (Audit.ON) Audit.check("flow of fluids", Double.compare(slope, fluid.getSlopeAngle(world, pos)) == 0);
        return slope;
    }

    static double slopeOf(Vector3d flow, int west, int north, int east, int south) {
        flow.set(depth(east) - depth(west), 0, depth(south) - depth(north)).normalize();
        return flow.x == 0 && flow.z == 0 ? -1000.0 : Math.atan2(flow.z, flow.x);
    }

    private boolean matches(Object logic, TilePosc pos) {
        return logic == fluid
                && (logic.getClass() == BlockLogicFluidFlowing.class || logic.getClass() == BlockLogicFluidStill.class)
                && pos.x() == x
                && pos.y() == y
                && pos.z() == z;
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
