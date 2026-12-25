package dev.kxnar.bta.mesh;

import dev.kxnar.bta.world.BlockCells;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogicFluid;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;
import net.minecraft.core.world.pos.TilePosc;

/** Only the current fluid block in the section rebuild owns these samples. */
public final class FluidCornerCache {
    public interface Source {
        FluidCornerCache btaopt$corners(boolean create);
    }

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static int checked, lightChecks;
    private BlockLogicFluid logic;
    private final float[] height = new float[4];
    private final byte[] light = new byte[9];
    private int x, y, z, ready, lit;
    private boolean sampling;

    private static final int[] CONTRIBUTION = {
        0xb0b, 0x102, 0x103, 0x104, 0x105, 0x106, 0x107, 0x108,
        0xb0b, 0xb0b, 0xb0b, 0xb0b, 0xb0b, 0xb0b, 0xb0b, 0xb0b
    };
    private static int planes;
    private final int[] weights = new int[9];
    private boolean prepared;

    // Each same-material cell contributes a count and an exact number of
    // eighths. The largest sum fits in six bits. The final divide and
    // subtraction still use Java float arithmetic in the original order.
    private static float heightOf(int total) {
        return 1.0f - (total & 255) * 0.125f / (total >> 8);
    }

    private boolean prepare(Block<?> block, ChunkCache cache, TilePosc cell) {
        if ((x & 15) == 0
                || (x & 15) == 15
                || (z & 15) == 0
                || (z & 15) == 15
                || y < 0
                || y >= 255
                || y + 1 >= cache.getHeightBlocks()
                || !cache.isChunkLoaded(cell)) return false;
        Chunk chunk = cache.getChunk(cell);
        if (chunk.getClass() != Chunk.class) return false;
        ChunkSection below = chunk.getSection(y >> 4), above = chunk.getSection((y + 1) >> 4);
        if (below.getClass() != ChunkSection.class
                || above.getClass() != ChunkSection.class
                || below.blocks == null
                || below.blocks.length != 4096
                || above.blocks != null && above.blocks.length != 4096
                || below.data != null
                        && (below.data.getClass() != ChunkUnsignedByteArray.class
                                || below.data.data == null
                                || below.data.data.length != 4096)) return false;
        int id = block.id();
        if (id <= 0 || Blocks.getBlock(id) != block || Blocks.getBlock(0) != Blocks.AIR) return false;
        int start = ((y & 15) << 8 | (z & 15) << 4 | (x & 15)) - 17;
        int upper = (start + 256) & 4095;
        var metadata = below.data;
        for (int row = 0; row < 3; row++)
            for (int col = 0; col < 3; col++) {
                int offset = (row << 4) + col;
                if ((below.blocks[start + offset] & BlockCells.ID_MASK) != id
                        || above.blocks != null && (above.blocks[upper + offset] & BlockCells.ID_MASK) != 0)
                    return false;
                weights[row * 3 + col] = CONTRIBUTION[
                        metadata == null ? 0 : metadata.get((x & 15) + col - 1, y & 15, (z & 15) + row - 1) & 15];
            }
        int north = weights[1] + weights[4], south = weights[4] + weights[7];
        height[0] = heightOf(weights[0] + weights[3] + north);
        height[1] = heightOf(weights[2] + weights[5] + north);
        height[2] = heightOf(weights[3] + weights[6] + south);
        height[3] = heightOf(weights[5] + weights[8] + south);
        ready = 15;
        if (AUDIT && ++planes == 256) System.out.println("AUDIT fluid planes=256");
        return true;
    }

    public boolean prepared() {
        return sampling && prepared;
    }

    public void start(BlockLogicFluid fluid, Block<?> block, ChunkCache source, TilePosc cell) {
        logic = fluid;
        x = cell.x();
        y = cell.y();
        z = cell.z();
        ready = lit = 0;
        sampling = true;
        prepared = prepare(block, source, cell);
    }

    public void finish() {
        sampling = false;
    }

    public void clear() {
        sampling = false;
        logic = null;
    }

    private int index(TilePosc pos) {
        int dx = pos.x() - x, dz = pos.z() - z;
        return pos.y() == y && ((dx | dz) & ~1) == 0 ? dx | dz << 1 : -1;
    }

    public void record(BlockLogicFluid fluid, TilePosc pos, float value) {
        if (fluid != logic || !sampling) return;
        int i = index(pos);
        if (i >= 0) {
            height[i] = value;
            ready |= 1 << i;
        }
    }

    public float height(BlockLogicFluid fluid, WorldSource source, TilePosc pos) {
        int i = index(pos);
        if (fluid != logic || ready != 15 || sampling && !prepared || i < 0) return fluid.getFluidHeight(source, pos);
        if (AUDIT) {
            if (Float.floatToRawIntBits(height[i]) != Float.floatToRawIntBits(fluid.getFluidHeight(source, pos)))
                throw new AssertionError("fluid corner");
            if (++checked == 256) System.out.println("AUDIT fluid corners=256");
        }
        return height[i];
    }

    public byte light(Block<?> block, WorldSource source, TilePosc pos) {
        int dx = pos.x() - x + 1, dz = pos.z() - z + 1;
        if (logic == null || block.getLogic() != logic || pos.y() != y + 1 || dx < 0 || dx > 2 || dz < 0 || dz > 2)
            return block.getLightIndex(source, pos);
        int i = dz * 3 + dx;
        if ((lit & 1 << i) == 0) {
            light[i] = block.getLightIndex(source, pos);
            lit |= 1 << i;
        } else if (AUDIT) {
            if (light[i] != block.getLightIndex(source, pos)) throw new AssertionError("fluid light");
            if (++lightChecks == 256) System.out.println("AUDIT fluid lights=256");
        }
        return light[i];
    }
}
