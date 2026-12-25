package dev.kxnar.bta.mixin.pacing;

import dev.kxnar.bta.pacing.LateTickView;
import dev.kxnar.bta.pacing.LoadingScreenHold;
import dev.kxnar.bta.pacing.TickBacklog;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.texture.AnimationScheduler;
import dev.kxnar.bta.threads.WorkerLimit;
import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.gui.error.ScreenConflictWarning;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.TextureManager;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.MinecraftException;
import net.minecraft.core.Timer;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Runs in every frame of a world, after the ticks and before anything is drawn. */
@Mixin(value = Minecraft.class, remap = false)
abstract class FrameStartMixin {
    @Shadow
    public TextureManager textureManager;

    @Shadow
    public volatile boolean isGamePaused;

    @Shadow
    @Final
    public Timer timer;

    @Shadow
    public WorldClient currentWorld;

    @Shadow
    public static Logger LOGGER;

    @Shadow
    public abstract void changeWorld(WorldClient world);

    @Shadow
    public abstract void displayScreen(Screen screen);

    @Shadow
    public PlayerLocal thePlayer;

    /** How far the clock is into a tick, whether or not the world has got there. */
    @Unique
    private float opt$part;

    /** Runs once the clock knows how many ticks to do. */
    @Inject(
            method = "run",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/input/MouseInput;update()V"),
            allow = 1)
    private void opt$due(CallbackInfo ci) {
        boolean ours = currentWorld != null && !currentWorld.isClientSide && thePlayer != null && !isGamePaused;
        // After a teleport there may be nothing around the player yet.
        boolean ready = !ours
                || TickSlicer.tickUnfinished()
                || !(currentWorld.getChunkProvider() instanceof ChunkStreamer stream)
                || stream.surroundingsReady(thePlayer.x, thePlayer.z);
        timer.frames = TickBacklog.ticksToBegin(timer.frames, ours, ready);
        opt$part = timer.partialTicks;
        if (TickBacklog.worldBehindClock()) timer.partialTicks = 1;
    }

    @Inject(
            method = "run",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;updatingLighting()Z"),
            allow = 1)
    private void opt$pace(CallbackInfo ci) {
        try {
            TickSlicer.slice(opt$part, timer.ticksPerSecond);
        } catch (MinecraftException e) {
            // As around runTick.
            currentWorld = null;
            LOGGER.error("MinecraftException occurred while attempting to run tick, exiting world!", e);
            changeWorld(null);
            displayScreen(new ScreenConflictWarning());
            return;
        }
        // Ticks may have caught up since, or not.
        if (!isGamePaused)
            timer.partialTicks = LateTickView.placePlayer(thePlayer, opt$part, GameSettings.ENABLE_VSYNC.value);
        if (textureManager instanceof AnimationScheduler.Sliced some) some.btaopt$slice(timer.partialTicks);
        LoadingScreenHold.frame();
        if (!isGamePaused) WorkerLimit.frameDone();
    }
}
