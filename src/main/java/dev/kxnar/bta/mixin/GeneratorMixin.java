package dev.kxnar.bta.mixin;

import dev.kxnar.bta.StreamProvider;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** BTA starts this thread in the superclass constructor. The pipeline has its own workers. */
@Mixin(value = ChunkProviderThreaded.ChunkGenThread.class, remap = false)
abstract class GeneratorMixin {
    @Shadow
    @Final
    private ChunkProviderThreaded chunkProvider;

    @Inject(method = "run", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$retire(CallbackInfo ci) {
        if (chunkProvider instanceof StreamProvider) ci.cancel();
    }
}
