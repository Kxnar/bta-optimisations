package btaoptimisations.worldgen;

import btaoptimisations.lighting.UnlitLava;
import java.util.List;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.TilePos;

/**
 * Blocks that a structure has placed in a column outside of the 3x3 that its worker had reserved, such as the far rooms of
 * a labyrinth. The next one to own that column places them.
 *
 * @param x the column
 * @param z the column
 * @param blocks two numbers for each block. The first is its position in the column: {@code y << 8 | z << 4 | x}. The
 *     second is {@code id << 8 | data}.
 */
record DistantWrites(int x, int z, int[] blocks, List<TileEntity> tiles) {
    /** For a column that is not live. The caller has to have reserved it. */
    void applyTo(Chunk chunk) {
        var pos = new ChunkTilePos();
        for (int i = 0; i < blocks.length; i += 2) {
            int position = blocks[i], idAndData = blocks[i + 1];
            pos.set(position & 15, position >> 8, position >> 4 & 15);
            chunk.setBlockIdDataRaw(pos, idAndData >> 8, idAndData & 255);
            UnlitLava.touch(chunk, position);
            if (!chunk.tileEntityMap.isEmpty() && !Blocks.getBlock(idAndData >> 8).isEntityTile)
                chunk.tileEntityMap.remove(pos);
        }
        for (TileEntity tile : tiles) {
            pos.set(tile.tilePos.x & 15, tile.tilePos.y, tile.tilePos.z & 15);
            if (chunk.getBlock(pos).isEntityTile) chunk.setTileEntity(pos, tile);
        }
        chunk.isModified = true;
    }

    /** For a live column. Only on the game thread. */
    void placeInWorld(World world, Chunk chunk) {
        for (int i = 0; i < blocks.length; i += 2) {
            int position = blocks[i], idAndData = blocks[i + 1];
            var pos = new TilePos(x * 16 + (position & 15), position >> 8, z * 16 + (position >> 4 & 15));
            var block = Blocks.getBlock(idAndData >> 8);
            if (world.setBlockTypeDataRaw(pos, block, idAndData & 255)) world.markBlockNeedsUpdate(pos);
            if (!block.isEntityTile)
                chunk.removeTileEntity(new ChunkTilePos(position & 15, position >> 8, position >> 4 & 15));
        }
        var local = new ChunkTilePos();
        for (TileEntity tile : tiles) {
            local.set(tile.tilePos.x & 15, tile.tilePos.y, tile.tilePos.z & 15);
            if (chunk.getBlock(local).isEntityTile) chunk.addTileEntity(tile);
        }
    }
}
