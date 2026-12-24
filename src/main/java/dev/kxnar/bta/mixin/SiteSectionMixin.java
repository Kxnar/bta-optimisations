package dev.kxnar.bta.mixin;

import dev.kxnar.bta.site.SiteChunk;
import net.minecraft.core.world.chunk.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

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
        return ((SiteChunk) (Object) chunk).btaopt$quiet() || section.isEmpty();
    }
}
