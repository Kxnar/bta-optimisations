package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Slices;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.render.*;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.util.helper.*;
import net.minecraft.core.world.*;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

/** The rest of a tick, from the first entity on, goes to {@link Slices}. */
@Mixin(value = Minecraft.class, remap = false)
abstract class SlicesMixin {
    @Shadow
    public WorldClient currentWorld;

    @Shadow
    public net.minecraft.client.entity.player.PlayerLocal thePlayer;

    @Shadow
    public ParticleEngine particleEngine;

    @Shadow
    public volatile boolean isGamePaused;

    @Shadow
    public static Logger LOGGER;

    @Shadow
    public abstract boolean isMultiplayerWorld();

    @Shadow
    public abstract void changeWorld(WorldClient world);

    @Shadow
    public abstract void changeWorld(WorldClient world, String title, Player player);

    @Shadow
    public abstract void usePortal(int dim, DyeColor colour);

    @Shadow
    public abstract void displayScreen(Screen screen);

    @Shadow
    public abstract void respawn(boolean multiplayer, int dim);

    @Unique
    private boolean opt$later;

    @Unique
    private final Runnable opt$rest = this::opt$rest;

    @Inject(method = "runTick", at = @At("HEAD"), allow = 1)
    private void opt$settle(CallbackInfo ci) {
        opt$later = false;
        Slices.finish();
    }

    @Redirect(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;updateEntities()V"),
            allow = 1)
    private void opt$entities(WorldClient world) {
        if (Slices.on() && !isMultiplayerWorld()) opt$later = true;
        else world.updateEntities();
    }

    @Redirect(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;tick()V"),
            allow = 1)
    private void opt$world(WorldClient world) {
        if (!opt$later) world.tick();
    }

    @Redirect(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;randomDisplayUpdates(III)V"),
            allow = 1)
    private void opt$display(WorldClient world, int x, int y, int z) {
        if (!opt$later) world.randomDisplayUpdates(x, y, z);
    }

    @Redirect(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/ParticleEngine;tick()V"),
            allow = 1)
    private void opt$particles(ParticleEngine engine) {
        if (!opt$later) engine.tick();
    }

    @Inject(method = "runTick", at = @At("RETURN"), allow = 1)
    private void opt$begin(CallbackInfo ci) {
        if (!opt$later) return;
        opt$later = false;
        Slices.begin(opt$rest, currentWorld.players.contains(thePlayer) ? thePlayer : null);
    }

    // What BTA does from there on.
    @Unique
    private void opt$rest() {
        try {
            currentWorld.updateEntities();
        } catch (StackOverflowError e) {
            LOGGER.error("Stack overflow while updating world entities! Closing world!", e);
            changeWorld(null);
            throw new RuntimeException(e);
        } catch (Throwable t) {
            LOGGER.error("Unhandled exception while updating world entities! Closing world!", t);
            changeWorld(null);
            throw t;
        }
        Slices.entitiesDone();
        Slices.tilesDone();
        try {
            currentWorld.tick();
        } catch (StackOverflowError e) {
            LOGGER.error("Stack overflow while updating world entities! Closing world!", e);
            changeWorld(null);
            throw new RuntimeException(e);
        } catch (Throwable t) {
            LOGGER.error("Unhandled exception while ticking world! Closing world!", t);
            changeWorld(null);
            throw t;
        }
        Slices.clockDone();
        Slices.pause();
        if (currentWorld != null)
            currentWorld.randomDisplayUpdates(
                    MathHelper.floor(thePlayer.x), MathHelper.floor(thePlayer.y), MathHelper.floor(thePlayer.z));
        Slices.pause();
        particleEngine.tick();
    }

    // Only the game thread can load worlds, draw and open menus.
    @Inject(
            method =
                    "changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V",
            at = @At("HEAD"),
            cancellable = true,
            allow = 1)
    private void opt$change(WorldClient world, String title, Player player, CallbackInfo ci) {
        if (Slices.away()) {
            Slices.errand(() -> changeWorld(world, title, player));
            ci.cancel();
        } else Slices.finish();
    }

    @Inject(method = "usePortal", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$portal(int dim, DyeColor colour, CallbackInfo ci) {
        if (!Slices.away()) return;
        Slices.errand(() -> usePortal(dim, colour));
        ci.cancel();
    }

    @Inject(method = "displayScreen", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$screen(Screen screen, CallbackInfo ci) {
        if (!Slices.away()) return;
        Slices.errand(() -> displayScreen(screen));
        ci.cancel();
    }

    @Inject(method = "respawn", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$respawn(boolean multiplayer, int dim, CallbackInfo ci) {
        if (!Slices.away()) return;
        Slices.errand(() -> respawn(multiplayer, dim));
        ci.cancel();
    }
}
