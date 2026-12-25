package btaoptimisations.mixin.worldgen;

import btaoptimisations.world.ChunkStreamer;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** BTA starts this thread in the constructor that {@link ChunkStreamer} inherits. It has workers of its own. */
@Mixin(value = ChunkProviderThreaded.ChunkGenThread.class, remap = false)
abstract class GeneratorThreadMixin {
    @Shadow
    @Final
    private ChunkProviderThreaded chunkProvider;

    @Inject(method = "run", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$stopAtOnce(CallbackInfo ci) {
        if (chunkProvider instanceof ChunkStreamer) ci.cancel();
    }
}
