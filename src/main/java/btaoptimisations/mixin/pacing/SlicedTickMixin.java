package btaoptimisations.mixin.pacing;

import btaoptimisations.pacing.TickSlicer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.util.helper.DyeColor;
import net.minecraft.core.util.helper.MathHelper;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hands most of a tick to {@link TickSlicer}, which can stop it and go on in the next frame. BTA's {@code runTick}
 * still does the beginning, which reads the keyboard and moves the player. The four calls that follow (entities,
 * world, glints, particles) do nothing there and are made by {@link #opt$restOfTick}.
 */
@Mixin(value = Minecraft.class, remap = false)
abstract class SlicedTickMixin {
    @Shadow
    public WorldClient currentWorld;

    @Shadow
    public PlayerLocal thePlayer;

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

    /** Whether this tick leaves the rest to the {@link TickSlicer}. Not in multiplayer. */
    @Unique
    private boolean opt$leavesRest;

    @Unique
    private final Runnable opt$restOfTick = this::opt$restOfTick;

    @Inject(method = "runTick", at = @At("HEAD"), allow = 1)
    private void opt$settle(CallbackInfo ci) {
        opt$leavesRest = false;
        TickSlicer.finish();
    }

    @Redirect(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;updateEntities()V"),
            allow = 1)
    private void opt$entities(WorldClient world) {
        if (TickSlicer.enabled() && !isMultiplayerWorld()) opt$leavesRest = true;
        else world.updateEntities();
    }

    @Redirect(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;tick()V"),
            allow = 1)
    private void opt$world(WorldClient world) {
        if (!opt$leavesRest) world.tick();
    }

    @Redirect(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;randomDisplayUpdates(III)V"),
            allow = 1)
    private void opt$display(WorldClient world, int x, int y, int z) {
        if (!opt$leavesRest) world.randomDisplayUpdates(x, y, z);
    }

    @Redirect(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/ParticleEngine;tick()V"),
            allow = 1)
    private void opt$particles(ParticleEngine engine) {
        if (!opt$leavesRest) engine.tick();
    }

    @Inject(method = "runTick", at = @At("RETURN"), allow = 1)
    private void opt$begin(CallbackInfo ci) {
        if (!opt$leavesRest) return;
        opt$leavesRest = false;
        TickSlicer.begin(opt$restOfTick, currentWorld.players.contains(thePlayer) ? thePlayer : null);
    }

    /** What BTA does from the entities on, with its handling of errors. */
    @Unique
    private void opt$restOfTick() {
        try {
            currentWorld.updateEntities();
        } catch (StackOverflowError e) {
            LOGGER.error("Stack overflow while updating world entities! Closing world!", e);
            changeWorld(null);
            throw new RuntimeException(e);
        } catch (Throwable thrown) {
            LOGGER.error("Unhandled exception while updating world entities! Closing world!", thrown);
            changeWorld(null);
            throw thrown;
        }
        TickSlicer.entitiesDone();
        TickSlicer.blockEntitiesDone();
        try {
            currentWorld.tick();
        } catch (StackOverflowError e) {
            LOGGER.error("Stack overflow while updating world entities! Closing world!", e);
            changeWorld(null);
            throw new RuntimeException(e);
        } catch (Throwable thrown) {
            LOGGER.error("Unhandled exception while ticking world! Closing world!", thrown);
            changeWorld(null);
            throw thrown;
        }
        TickSlicer.clockDone();
        TickSlicer.yieldPoint();
        if (currentWorld != null)
            currentWorld.randomDisplayUpdates(
                    MathHelper.floor(thePlayer.x), MathHelper.floor(thePlayer.y), MathHelper.floor(thePlayer.z));
        TickSlicer.yieldPoint();
        particleEngine.tick();
    }

    // ---- A tick may run on a thread of its own, but only the game thread can load worlds and open menus.

    @Inject(
            method =
                    "changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V",
            at = @At("HEAD"),
            cancellable = true,
            allow = 1)
    private void opt$change(WorldClient world, String title, Player player, CallbackInfo ci) {
        if (TickSlicer.onTickThread()) {
            TickSlicer.runOnGameThread(() -> changeWorld(world, title, player));
            ci.cancel();
        } else TickSlicer.finish();
    }

    @Inject(method = "usePortal", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$portal(int dim, DyeColor colour, CallbackInfo ci) {
        if (!TickSlicer.onTickThread()) return;
        TickSlicer.runOnGameThread(() -> usePortal(dim, colour));
        ci.cancel();
    }

    @Inject(method = "displayScreen", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$screen(Screen screen, CallbackInfo ci) {
        if (!TickSlicer.onTickThread()) return;
        TickSlicer.runOnGameThread(() -> displayScreen(screen));
        ci.cancel();
    }

    @Inject(method = "respawn", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$respawn(boolean multiplayer, int dim, CallbackInfo ci) {
        if (!TickSlicer.onTickThread()) return;
        TickSlicer.runOnGameThread(() -> respawn(multiplayer, dim));
        ci.cancel();
    }
}
