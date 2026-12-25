package dev.kxnar.bta.mixin;

import dev.kxnar.bta.SharedLight;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value = ChunkSection.class, remap = false)
abstract class LightStorageMixin implements SharedLight.Writable {
    @Inject(method = "setLightLevel", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$light(LightLayer layer, ChunkSectionTilePosc pos, int value, CallbackInfo ci) {
        if (SharedLight.unchanged((ChunkSection) (Object) this, layer, value)) ci.cancel();
    }

    @Inject(method = "setChunkSectionData", at = @At("HEAD"), allow = 1)
    private void opt$detach(CallbackInfoReturnable<Integer> cir) {
        SharedLight.write((ChunkSection) (Object) this);
    }
}
