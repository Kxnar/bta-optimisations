package dev.kxnar.bta.mixin.mesh;

import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Reads the data of a block straight from the section. Models ask for it all the time, and BTA goes through
 * several calls with new objects.
 */
@Mixin(value = ChunkCache.class, remap = false)
abstract class ModelBlockDataMixin {
    @Unique
    private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$metaReads;

    @Redirect(
            method = "getBlockData",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;getBlockData(Lnet/minecraft/core/world/pos/ChunkTilePosc;)I"),
            allow = 1)
    private int opt$metadata(Chunk chunk, ChunkTilePosc pos) {
        if (chunk.getClass() == Chunk.class && pos.getClass() == ChunkTilePos.class && pos.inBounds()) {
            ChunkSection part = chunk.getSection(pos.y() >> 4);
            if (part.getClass() == ChunkSection.class) {
                int result =
                        part.blocks == null || part.data == null ? 0 : part.data.get(pos.x(), pos.y() & 15, pos.z());
                if (opt$audit) {
                    if (result != chunk.getBlockData(pos)) throw new AssertionError("model metadata");
                    if (++opt$metaReads == 10000) System.out.println("AUDIT model data=10000");
                }
                return result;
            }
        }
        return chunk.getBlockData(pos);
    }
}
