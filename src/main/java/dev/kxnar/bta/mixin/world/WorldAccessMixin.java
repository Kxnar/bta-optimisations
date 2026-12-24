package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.BlockCursor;
import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.worldgen.WorkerWorld;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.material.Material;
import net.minecraft.core.world.World;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Eliminate transient TilePos and ChunkTilePos allocations on hot WorldClient queries
 * without cancellable @Inject wrappers (no CallbackInfoReturnable or primitive boxing).
 */
@Mixin(value = World.class, remap = false)
abstract class WorldAccessMixin implements WorldSource {
    @Shadow
    @Final
    private ChunkProvider chunkProvider;

    @Shadow
    public abstract Chunk getChunkFromChunkCoords(int x, int z);

    @Shadow
    public abstract Block<?> getBlockType(TilePosc pos);

    @Unique
    private static final ThreadLocal<TilePos> opt$airPos = ThreadLocal.withInitial(TilePos::new);

    @Unique
    private static final ThreadLocal<ChunkTilePos> opt$blockPos = ThreadLocal.withInitial(ChunkTilePos::new);

    @Redirect(
            method = "isAirBlock(III)Z",
            at = @At(value = "NEW", target = "(III)Lnet/minecraft/core/world/pos/TilePos;"),
            allow = 1)
    private TilePos opt$airPos(int x, int y, int z) {
        // The original reads the position again after it has the column. If that has to be made first,
        // this thread may ask the same of another world in between.
        boolean there = ((Object) this).getClass() == WorldClient.class
                ? chunkProvider instanceof ChunkStreamer stream && stream.findIfOwned(x >> 4, z >> 4) != null
                : (Object) this instanceof WorkerWorld;
        return there ? opt$airPos.get().set(x, y, z) : new TilePos(x, y, z);
    }

    @Redirect(
            method = {
                "getBlockType(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/block/Block;",
                "getBlockData(Lnet/minecraft/core/world/pos/TilePosc;)I"
            },
            at =
                    @At(
                            value = "NEW",
                            target =
                                    "(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/world/pos/ChunkTilePos;"),
            require = 2,
            allow = 2)
    private ChunkTilePos opt$localPos(TilePosc pos) {
        return ((Object) this).getClass() == WorldClient.class
                ? opt$blockPos.get().set(pos)
                : new ChunkTilePos(pos);
    }

    @Unique
    private Chunk opt$chunk(int cx, int cz) {
        if (chunkProvider instanceof ChunkStreamer stream) {
            Chunk chunk = stream.findIfOwned(cx, cz);
            if (chunk != null) return chunk;
        }
        return getChunkFromChunkCoords(cx, cz);
    }

    // The exact WorldClient uses the pinned World height (256 even on short terrain).
    @Unique
    private static boolean opt$inBounds(int x, int y, int z) {
        return (y & ~255) == 0
                && Integer.compareUnsigned(x + 32000000, 64000000) <= 0
                && Integer.compareUnsigned(z + 32000000, 64000000) <= 0;
    }

    @Override
    public int getBlockId(int x, int y, int z) {
        if (((Object) this).getClass() != WorldClient.class)
            return opt$slowBlock(x, y, z).id();
        if (!opt$inBounds(x, y, z)) return Blocks.AIR.id();
        Chunk chunk = opt$chunk(x >> 4, z >> 4);
        if (chunk.getClass() != Chunk.class)
            return opt$customBlock(chunk, x, y, z).id();
        return Blocks.getBlock(BlockCursor.blockLocal(chunk, x & 15, y, z & 15)).id();
    }

    @Override
    public Block<?> getBlock(int x, int y, int z) {
        if (((Object) this).getClass() != WorldClient.class) return opt$slowBlock(x, y, z);
        if (!opt$inBounds(x, y, z)) return Blocks.AIR;
        Chunk chunk = opt$chunk(x >> 4, z >> 4);
        if (chunk.getClass() != Chunk.class) return opt$customBlock(chunk, x, y, z);
        return Blocks.getBlock(BlockCursor.blockLocal(chunk, x & 15, y, z & 15));
    }

    @Override
    public Material getBlockMaterial(int x, int y, int z) {
        if (((Object) this).getClass() != WorldClient.class) return opt$slowMaterial(x, y, z);
        return getBlock(x, y, z).getMaterial();
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        if (((Object) this).getClass() != WorldClient.class) return opt$slowData(x, y, z);
        if (!opt$inBounds(x, y, z)) return 0;
        Chunk chunk = opt$chunk(x >> 4, z >> 4);
        if (chunk.getClass() != Chunk.class) return opt$customData(chunk, x, y, z);
        return BlockCursor.dataLocal(chunk, x & 15, y, z & 15);
    }

    @Unique
    private Block<?> opt$slowBlock(int x, int y, int z) {
        return getBlockType(new TilePos(x, y, z));
    }

    @Unique
    private Material opt$slowMaterial(int x, int y, int z) {
        return getBlockMaterial(new TilePos(x, y, z));
    }

    @Unique
    private int opt$slowData(int x, int y, int z) {
        return getBlockData(new TilePos(x, y, z));
    }

    @Unique
    private static Block<?> opt$customBlock(Chunk chunk, int x, int y, int z) {
        return chunk.getBlock(new ChunkTilePos(x & 15, y, z & 15));
    }

    @Unique
    private static int opt$customData(Chunk chunk, int x, int y, int z) {
        return chunk.getBlockData(new ChunkTilePos(x & 15, y, z & 15));
    }
}
