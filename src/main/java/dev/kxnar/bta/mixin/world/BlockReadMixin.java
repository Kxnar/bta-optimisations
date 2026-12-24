package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.BlockCursor;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(
        value = {World.class, ChunkCache.class},
        remap = false)
abstract class BlockReadMixin {
    // Preserve World/ChunkCache bounds, loaded tests and chunk requests at the call site.
    @Redirect(
            method = "getBlockType",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;getBlock(Lnet/minecraft/core/world/pos/ChunkTilePosc;)Lnet/minecraft/core/block/Block;"),
            allow = 1)
    private Block<?> opt$read(Chunk chunk, ChunkTilePosc pos) {
        if (chunk.getClass() != Chunk.class) return chunk.getBlock(pos);
        return Blocks.getBlock(BlockCursor.block(chunk, pos));
    }
}
