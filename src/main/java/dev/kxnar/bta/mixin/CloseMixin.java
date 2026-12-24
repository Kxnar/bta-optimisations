package dev.kxnar.bta.mixin;

import dev.kxnar.bta.FinalWrites;
import dev.kxnar.bta.SaveBatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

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
        if (!FinalWrites.detached(currentWorld)) provider.unloadAllChunks();
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;onUnload()V"),
            allow = 1)
    private void opt$unloadWorld(WorldClient world) {
        if (!FinalWrites.detached(world)) world.onUnload();
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;close()V"),
            allow = 1)
    private void opt$stopWorld(WorldClient world) {
        if (!FinalWrites.detached(world)) world.close();
    }

    @Inject(method = "runTick", at = @At("HEAD"), allow = 1)
    private void opt$retire(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        FinalWrites.poll();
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
    private void opt$finalSave(WorldClient world, net.minecraft.core.world.ProgressListener progress) {
        SaveBatch.finalSave(world, progress);
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/ChunkLoader;isSaving()Z"),
            allow = 1)
    private boolean opt$drain(ChunkLoader loader) {
        return SaveBatch.await(currentWorld, loader);
    }
}
