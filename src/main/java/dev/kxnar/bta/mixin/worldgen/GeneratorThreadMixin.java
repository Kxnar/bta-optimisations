package dev.kxnar.bta.mixin.worldgen;

import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** BTA starts this thread in the superclass constructor. The pipeline has its own workers. */
@Mixin(value = ChunkProviderThreaded.ChunkGenThread.class, remap = false)
abstract class GeneratorThreadMixin {
    @Shadow
    @Final
    private ChunkProviderThreaded chunkProvider;

    @Inject(method = "run", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$retire(CallbackInfo ci) {
        if (chunkProvider instanceof ChunkStreamer) ci.cancel();
    }
}
