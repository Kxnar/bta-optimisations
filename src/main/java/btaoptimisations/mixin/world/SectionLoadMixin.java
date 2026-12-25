package btaoptimisations.mixin.world;

import btaoptimisations.world.ChunkHooks;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Loading a column tells each of its blocks, and nearly all of them do nothing. A column that has none that would
 * is skipped.
 */
@Mixin(value = ChunkSection.class, remap = false)
abstract class SectionLoadMixin {
    @Shadow
    @Final
    public Chunk chunk;

    @Redirect(
            method = "onLoad",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/ChunkSection;isEmpty()Z"),
            allow = 1)
    private boolean opt$nothingToTell(ChunkSection section) {
        return ChunkHooks.of(chunk).btaopt$ignoresLoading() || section.isEmpty();
    }
}
