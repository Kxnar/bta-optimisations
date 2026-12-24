package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.ChunkHooks;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Loading a column calls onChunkLoad on each of its blocks, and nearly all of them do nothing. */
@Mixin(value = ChunkSection.class, remap = false)
abstract class SiteSectionMixin {
    @Shadow
    @Final
    public Chunk chunk;

    @Redirect(
            method = "onLoad",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/ChunkSection;isEmpty()Z"),
            allow = 1)
    private boolean opt$quiet(ChunkSection section) {
        return ((ChunkHooks) (Object) chunk).btaopt$quiet() || section.isEmpty();
    }
}
