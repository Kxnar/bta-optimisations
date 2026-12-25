package btaoptimisations.mixin.world;

import btaoptimisations.world.BlockCells;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.material.Material;
import net.minecraft.core.world.World;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkTilePosc;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Asking a world for a block. BTA makes three objects for its position on the way: within the world, the column
 * and the section. This reads the array of the section right away. A world or a column of any other class than
 * BTA's own may have its reasons to answer differently, so it is asked as before.
 */
@Mixin(value = World.class, remap = false)
abstract class BlockAccessMixin implements WorldSource {
    @Shadow
    public abstract Chunk getChunkFromChunkCoords(int x, int z);

    @Shadow
    public abstract Block<?> getBlockType(TilePosc pos);

    @Redirect(
            method = "getBlockType",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;getBlock(Lnet/minecraft/core/world/pos/ChunkTilePosc;)Lnet/minecraft/core/block/Block;"),
            allow = 1)
    private Block<?> opt$getBlock(Chunk chunk, ChunkTilePosc pos) {
        if (chunk.getClass() != Chunk.class) return chunk.getBlock(pos);
        return Blocks.getBlock(BlockCells.id(chunk, pos.x(), pos.y(), pos.z()));
    }

    /** The column to read this block from, or null if BTA has to do it. */
    @Unique
    private Chunk opt$chunkAt(int x, int y, int z) {
        // The heights 0 to 255 fit into the lowest eight bits. All others, also negative ones, have a bit above them.
        boolean isOutside = (y & ~255) != 0;
        if (((Object) this).getClass() != WorldClient.class || isOutside) return null;
        if (x < -32000000 || x > 32000000 || z < -32000000 || z > 32000000) return null;
        Chunk chunk = getChunkFromChunkCoords(x >> 4, z >> 4);
        return chunk.getClass() == Chunk.class ? chunk : null;
    }

    @Override
    public Block<?> getBlock(int x, int y, int z) {
        Chunk chunk = opt$chunkAt(x, y, z);
        if (chunk == null) return getBlockType(new TilePos(x, y, z));
        return Blocks.getBlock(BlockCells.id(chunk, x & 15, y, z & 15));
    }

    @Override
    public int getBlockId(int x, int y, int z) {
        return getBlock(x, y, z).id();
    }

    @Override
    public Material getBlockMaterial(int x, int y, int z) {
        if (((Object) this).getClass() != WorldClient.class) return getBlockMaterial(new TilePos(x, y, z));
        return getBlock(x, y, z).getMaterial();
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        Chunk chunk = opt$chunkAt(x, y, z);
        if (chunk == null) return getBlockData(new TilePos(x, y, z));
        return BlockCells.data(chunk, x & 15, y, z & 15);
    }
}
