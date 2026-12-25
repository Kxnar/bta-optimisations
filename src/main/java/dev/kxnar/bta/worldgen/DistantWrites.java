package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.lighting.UnlitLava;
import java.util.List;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.TilePos;

/**
 * Blocks that a structure placed outside the 3x3 its worker held, such as the
 * far rooms of a labyrinth. Applied by whoever owns the target column next.
 */
record DistantWrites(int x, int z, int[] blocks, List<TileEntity> tiles) {
    /** Exclusive owner, column not published. */
    void applyTo(Chunk chunk) {
        var pos = new ChunkTilePos();
        for (int i = 0; i < blocks.length; i += 2) {
            int at = blocks[i], value = blocks[i + 1];
            pos.set(at & 15, at >> 8, at >> 4 & 15);
            chunk.setBlockIdDataRaw(pos, value >> 8, value & 255);
            UnlitLava.touch(chunk, at);
            if (!chunk.tileEntityMap.isEmpty() && !Blocks.getBlock(value >> 8).isEntityTile)
                chunk.tileEntityMap.remove(pos);
        }
        for (TileEntity tile : tiles) {
            pos.set(tile.tilePos.x & 15, tile.tilePos.y, tile.tilePos.z & 15);
            if (chunk.getBlock(pos).isEntityTile) chunk.setTileEntity(pos, tile);
        }
        chunk.isModified = true;
    }

    /** Game thread, column already live. */
    void placeInWorld(World world, Chunk chunk) {
        for (int i = 0; i < blocks.length; i += 2) {
            int at = blocks[i], value = blocks[i + 1];
            var pos = new TilePos(x * 16 + (at & 15), at >> 8, z * 16 + (at >> 4 & 15));
            var block = Blocks.getBlock(value >> 8);
            if (world.setBlockTypeDataRaw(pos, block, value & 255)) world.markBlockNeedsUpdate(pos);
            if (!block.isEntityTile) chunk.removeTileEntity(new ChunkTilePos(at & 15, at >> 8, at >> 4 & 15));
        }
        var local = new ChunkTilePos();
        for (TileEntity tile : tiles) {
            local.set(tile.tilePos.x & 15, tile.tilePos.y, tile.tilePos.z & 15);
            if (chunk.getBlock(local).isEntityTile) chunk.addTileEntity(tile);
        }
    }
}
