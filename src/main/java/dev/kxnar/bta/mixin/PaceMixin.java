package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Animations;
import dev.kxnar.bta.Slices;
import dev.kxnar.bta.site.Crew;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.MinecraftException;
import org.slf4j.Logger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.TextureManager;
import net.minecraft.core.Timer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Runs in every frame of a world, after the ticks and before anything is drawn. */
@Mixin(value=Minecraft.class,remap=false)
abstract class PaceMixin {
    @Shadow public TextureManager textureManager;
    @Shadow public volatile boolean isGamePaused;
    @Shadow @Final public Timer timer;

    @Shadow public WorldClient currentWorld;
    @Shadow public static Logger LOGGER;
    @Shadow public abstract void changeWorld(WorldClient world);
    @Shadow public abstract void displayScreen(Screen screen);

    @Inject(method="run",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/world/WorldClient;updatingLighting()Z"),allow=1)
    private void opt$pace(CallbackInfo ci) {
        try { Slices.slice(timer.partialTicks,timer.ticksPerSecond); }
        catch (MinecraftException e) {
            // As around runTick.
            currentWorld=null;
            LOGGER.error("MinecraftException occurred while attempting to run tick, exiting world!",e);
            changeWorld(null);
            displayScreen(new net.minecraft.client.gui.error.ScreenConflictWarning());
            return;
        }
        if (textureManager instanceof Animations.Sliced some) some.btaopt$slice(timer.partialTicks);
        if (!isGamePaused) Crew.frame();
    }
}
