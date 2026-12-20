package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Cells;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.*;
import net.minecraft.core.block.material.Material;
import net.minecraft.core.world.*;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;

/**
 * Eliminate transient TilePos and ChunkTilePos allocations on hot WorldClient queries
 * without cancellable @Inject wrappers (no CallbackInfoReturnable or primitive boxing).
 */
@Mixin(value=World.class, remap=false)
abstract class WorldAccessMixin implements WorldSource {
    @Shadow public abstract Chunk getChunkFromChunkCoords(int x, int z);
    @Shadow public abstract Block<?> getBlockType(TilePosc pos);

    // The exact WorldClient uses the pinned World height (256 even on short terrain).
    @Unique private static boolean opt$inBounds(int x, int y, int z) {
        return (y & ~255) == 0
                && Integer.compareUnsigned(x + 32000000, 64000000) <= 0
                && Integer.compareUnsigned(z + 32000000, 64000000) <= 0;
    }

    @Override
    public int getBlockId(int x, int y, int z) {
        if (((Object)this).getClass() != WorldClient.class) return opt$slowBlock(x, y, z).id();
        if (!opt$inBounds(x, y, z)) return Blocks.AIR.id();
        Chunk chunk = getChunkFromChunkCoords(x >> 4, z >> 4);
        if (chunk.getClass() != Chunk.class) return opt$customBlock(chunk, x, y, z).id();
        return Blocks.getBlock(Cells.blockLocal(chunk, x & 15, y, z & 15)).id();
    }

    @Override
    public Block<?> getBlock(int x, int y, int z) {
        if (((Object)this).getClass() != WorldClient.class) return opt$slowBlock(x, y, z);
        if (!opt$inBounds(x, y, z)) return Blocks.AIR;
        Chunk chunk = getChunkFromChunkCoords(x >> 4, z >> 4);
        if (chunk.getClass() != Chunk.class) return opt$customBlock(chunk, x, y, z);
        return Blocks.getBlock(Cells.blockLocal(chunk, x & 15, y, z & 15));
    }

    @Override
    public Material getBlockMaterial(int x, int y, int z) {
        if (((Object)this).getClass() != WorldClient.class) return opt$slowMaterial(x, y, z);
        return getBlock(x, y, z).getMaterial();
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        if (((Object)this).getClass() != WorldClient.class) return opt$slowData(x, y, z);
        if (!opt$inBounds(x, y, z)) return 0;
        Chunk chunk = getChunkFromChunkCoords(x >> 4, z >> 4);
        if (chunk.getClass() != Chunk.class) return opt$customData(chunk, x, y, z);
        return Cells.dataLocal(chunk, x & 15, y, z & 15);
    }

    @Unique private Block<?> opt$slowBlock(int x, int y, int z) {
        return getBlockType(new TilePos(x, y, z));
    }

    @Unique private Material opt$slowMaterial(int x, int y, int z) {
        return getBlockMaterial(new TilePos(x, y, z));
    }

    @Unique private int opt$slowData(int x, int y, int z) {
        return getBlockData(new TilePos(x, y, z));
    }

    @Unique private static Block<?> opt$customBlock(Chunk chunk, int x, int y, int z) {
        return chunk.getBlock(new ChunkTilePos(x & 15, y, z & 15));
    }

    @Unique private static int opt$customData(Chunk chunk, int x, int y, int z) {
        return chunk.getBlockData(new ChunkTilePos(x & 15, y, z & 15));
    }
}
