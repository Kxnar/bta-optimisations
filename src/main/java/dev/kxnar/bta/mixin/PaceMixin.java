package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Animations;
import dev.kxnar.bta.Slices;
import dev.kxnar.bta.site.Crew;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.render.TextureManager;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.MinecraftException;
import net.minecraft.core.Timer;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Runs in every frame of a world, after the ticks and before anything is drawn. */
@Mixin(value = Minecraft.class, remap = false)
abstract class PaceMixin {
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
    public net.minecraft.client.entity.player.PlayerLocal thePlayer;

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
                || Slices.busy()
                || !(currentWorld.getChunkProvider() instanceof dev.kxnar.bta.StreamProvider stream)
                || stream.settled(thePlayer.x, thePlayer.z);
        timer.frames = Slices.due(timer.frames, ours, ready);
        opt$part = timer.partialTicks;
        if (Slices.behind()) timer.partialTicks = 1;
    }

    @Inject(
            method = "run",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;updatingLighting()Z"),
            allow = 1)
    private void opt$pace(CallbackInfo ci) {
        try {
            Slices.slice(opt$part, timer.ticksPerSecond);
        } catch (MinecraftException e) {
            // As around runTick.
            currentWorld = null;
            LOGGER.error("MinecraftException occurred while attempting to run tick, exiting world!", e);
            changeWorld(null);
            displayScreen(new net.minecraft.client.gui.error.ScreenConflictWarning());
            return;
        }
        // Ticks may have caught up since, or not.
        if (!isGamePaused)
            timer.partialTicks =
                    Slices.settle(thePlayer, opt$part, net.minecraft.client.option.GameSettings.ENABLE_VSYNC.value);
        if (textureManager instanceof Animations.Sliced some) some.btaopt$slice(timer.partialTicks);
        dev.kxnar.bta.Veil.frame();
        if (!isGamePaused) Crew.frame();
    }
}
