package dev.kxnar.bta.mixin.save;

import dev.kxnar.bta.save.ChunkSaveBatch;
import dev.kxnar.bta.save.WorldCloser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Minecraft.class, remap = false)
abstract class CloseMixin {
    @Shadow
    public WorldClient currentWorld;

    @Unique
    private static final String opt$change =
            "changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V";

    @Redirect(
            method = opt$change,
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;unloadAllChunks()V"),
            allow = 1)
    private void opt$unloadChunks(ChunkProvider provider) {
        if (!WorldCloser.detached(currentWorld)) provider.unloadAllChunks();
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;onUnload()V"),
            allow = 1)
    private void opt$unloadWorld(WorldClient world) {
        if (!WorldCloser.detached(world)) world.onUnload();
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;close()V"),
            allow = 1)
    private void opt$stopWorld(WorldClient world) {
        if (!WorldCloser.detached(world)) world.close();
    }

    @Inject(method = "runTick", at = @At("HEAD"), allow = 1)
    private void opt$retire(CallbackInfo ci) {
        WorldCloser.poll();
    }

    @Redirect(
            method = opt$change,
            at =
                    @At(
                            value = "INVOKE",
                            ordinal = 0,
                            target =
                                    "Lnet/minecraft/client/world/WorldClient;saveWorldIndirectly(Lnet/minecraft/core/world/ProgressListener;)V"),
            allow = 1)
    private void opt$finalSave(WorldClient world, ProgressListener progress) {
        ChunkSaveBatch.finalSave(world, progress);
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/ChunkLoader;isSaving()Z"),
            allow = 1)
    private boolean opt$drain(ChunkLoader loader) {
        return ChunkSaveBatch.await(currentWorld, loader);
    }
}
