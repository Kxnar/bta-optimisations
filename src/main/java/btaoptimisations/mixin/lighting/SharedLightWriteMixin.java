package btaoptimisations.mixin.lighting;

import btaoptimisations.lighting.SharedLightPages;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A section whose light is the same everywhere shares it with others ({@link SharedLightPages}) until something
 * writes to it.
 */
@Mixin(value = ChunkSection.class, remap = false)
abstract class SharedLightWriteMixin implements SharedLightPages.Writable {
    @Inject(method = "setLightLevel", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$light(LightLayer layer, ChunkSectionTilePosc pos, int value, CallbackInfo ci) {
        if (SharedLightPages.alreadyHas((ChunkSection) (Object) this, layer, value)) ci.cancel();
    }

    @Inject(method = "setChunkSectionData", at = @At("HEAD"), allow = 1)
    private void opt$detach(CallbackInfoReturnable<Integer> cir) {
        SharedLightPages.unshare((ChunkSection) (Object) this);
    }
}
