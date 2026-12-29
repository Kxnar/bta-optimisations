package dev.kxnar.bta.mixin.save;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.pacing.LoadingScreenHold;
import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.util.helper.DyeColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The {@link ChunkStreamer} of the world: its work in each frame, and what is different while a world is being
 * opened.
 */
@Mixin(value = Minecraft.class, remap = false)
abstract class WorldChangeMixin {
    @Shadow
    public WorldClient currentWorld;

    @Shadow
    public PlayerLocal thePlayer;

    @Shadow
    public volatile boolean isGamePaused;

    @WrapMethod(method = "usePortal")
    private void opt$portalTravel(int dimension, DyeColor colour, Operation<Void> original) {
        if (currentWorld != null && currentWorld.getChunkProvider() instanceof ChunkStreamer source)
            source.throughPortal(() -> original.call(dimension, colour));
        else original.call(dimension, colour);
    }

    @Inject(
            method = "run",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;updatingLighting()Z"),
            allow = 1)
    private void opt$advance(CallbackInfo ci) {
        if (isGamePaused || thePlayer == null || currentWorld.isClientSide) return;
        var provider = currentWorld.getChunkProvider();
        if (provider instanceof ChunkStreamer local) local.frame();
    }

    @Inject(
            method =
                    "changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V",
            at = @At("HEAD"),
            allow = 1)
    private void opt$leave(CallbackInfo ci) {
        LoadingScreenHold.end();
    }

    /** BTA has all memory cleaned up each time a world is opened or left, which takes long. */
    @Redirect(
            method = {
                "startWorld",
                "shutdownMinecraftApplet",
                "changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V"
            },
            at = @At(value = "INVOKE", target = "Ljava/lang/System;gc()V"),
            require = 3,
            allow = 3)
    private void opt$collect() {
        // The last thing that changeWorld does before it takes down the loading screen.
        if (currentWorld != null && !currentWorld.isClientSide && currentWorld.getClass() == WorldClient.class)
            LoadingScreenHold.begin();
        if (currentWorld != null && currentWorld.getClass() != WorldClient.class) System.gc();
    }

    /** BTA loads the surroundings by asking for a block of each column. We have loaded what is needed already. */
    @Redirect(
            method = "prepareLevel",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;getBlockId(III)I"),
            allow = 1)
    private int opt$spawnColumn(WorldClient world, int x, int y, int z) {
        if (thePlayer == null
                && world.getChunkProvider() instanceof ChunkStreamer stream
                && stream.certainlyEmpty(x >> 4, z >> 4)) return 0;
        return world.getBlockId(x, y, z);
    }
}
