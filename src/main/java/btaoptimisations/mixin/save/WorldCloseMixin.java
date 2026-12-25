package btaoptimisations.mixin.save;

import btaoptimisations.save.WorldCloser;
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

/** What BTA does when the player leaves a world, unless {@link WorldCloser} does it later. */
@Mixin(value = Minecraft.class, remap = false)
abstract class WorldCloseMixin {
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
        if (!WorldCloser.isDetached(currentWorld)) provider.unloadAllChunks();
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;onUnload()V"),
            allow = 1)
    private void opt$unloadWorld(WorldClient world) {
        if (!WorldCloser.isDetached(world)) world.onUnload();
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;close()V"),
            allow = 1)
    private void opt$stopWorld(WorldClient world) {
        if (!WorldCloser.isDetached(world)) world.close();
    }

    @Inject(method = "runTick", at = @At("HEAD"), allow = 1)
    private void opt$retire(CallbackInfo ci) {
        WorldCloser.unloadWhenCaptured();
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
        WorldCloser.save(world, progress);
    }

    @Redirect(
            method = opt$change,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/ChunkLoader;isSaving()Z"),
            allow = 1)
    private boolean opt$drain(ChunkLoader loader) {
        return WorldCloser.isSaving(currentWorld, loader);
    }
}
