package dev.kxnar.bta.mixin.pacing;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.camera.CameraUtil;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.shader.ShaderHelper;
import net.minecraft.client.sound.SoundEngine;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.material.Material;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Parts of the game that only matter for the picture or the sound. If they ask for a column that is still being
 * made, they get an empty one, as the player sees it too. BTA would generate it on the spot.
 */
final class WithoutWaitingMixin {
    private WithoutWaitingMixin() {}

    /** The last colour pass runs outside updateCameraAndRender. It must see the same water and lava as the world pass. */
    @Mixin(value = ShaderHelper.class, remap = false)
    abstract static class Camera {
        @Redirect(
                method = "setUniforms",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/render/camera/CameraUtil;isUnderLiquid(Lnet/minecraft/client/render/camera/ICamera;Lnet/minecraft/core/world/World;Lnet/minecraft/core/block/material/Material;F)Z"),
                require = 2,
                allow = 2)
        private static boolean opt$liquid(ICamera camera, World world, Material material, float partialTicks) {
            boolean before = ChunkStreamer.neverWait;
            ChunkStreamer.neverWait = true;
            try {
                return CameraUtil.isUnderLiquid(camera, world, material, partialTicks);
            } finally {
                ChunkStreamer.neverWait = before;
            }
        }
    }

    /** The clouds take the wind from the column at the origin of the world, in every tick. */
    @Mixin(value = RenderGlobal.class, remap = false)
    abstract static class Sky {
        @WrapMethod(method = "tick")
        private void opt$quiet(Operation<Void> run) {
            ChunkStreamer.withoutWaiting(() -> run.call());
        }
    }

    @Mixin(value = WorldRenderer.class, remap = false)
    abstract static class View {
        @WrapMethod(method = "getMouseOver")
        private void opt$aim(float partialTicks, Operation<Void> run) {
            ChunkStreamer.withoutWaiting(() -> run.call(partialTicks));
        }

        @WrapMethod(method = "updateRenderer")
        private void opt$rain(Operation<Void> run) {
            ChunkStreamer.withoutWaiting(() -> run.call());
        }

        @WrapMethod(method = "updateCameraAndRender")
        private void opt$draw(float partialTicks, Operation<Void> run) {
            ChunkStreamer.withoutWaiting(() -> run.call(partialTicks));
        }
    }

    /** Glitter and drips near the player. This and the next can pause until the next frame: TickSlicer switches neverWait. */
    @Mixin(value = World.class, remap = false)
    abstract static class Glints {
        @WrapMethod(method = "randomDisplayUpdates(III)V")
        private void opt$quiet(int x, int y, int z, Operation<Void> run) {
            ChunkStreamer.withoutWaiting(() -> run.call(x, y, z));
        }
    }

    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles {
        @WrapMethod(method = "tick")
        private void opt$quiet(Operation<Void> run) {
            ChunkStreamer.withoutWaiting(() -> run.call());
        }
    }

    /** Asks whether the player is in a cave. */
    @Mixin(value = SoundEngine.class, remap = false)
    abstract static class Ears {
        @WrapMethod(method = "tick")
        private void opt$quiet(Operation<Void> run) {
            ChunkStreamer.withoutWaiting(() -> run.call());
        }
    }

    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Head {
        /** Every 30 ticks BTA has the columns around the player loaded. They always are, or are on their way. */
        @WrapOperation(
                method = "runTick",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/world/WorldClient;joinEntityInSurroundings(Lnet/minecraft/core/entity/Entity;)V"),
                allow = 1)
        private void opt$join(WorldClient world, Entity player, Operation<Void> run) {
            ChunkStreamer.withoutWaiting(() -> run.call(world, player));
        }

        @Redirect(
                method = "run",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/player/PlayerLocal;isInWall()Z"),
                allow = 1)
        private boolean opt$inside(PlayerLocal player) {
            boolean before = ChunkStreamer.neverWait;
            ChunkStreamer.neverWait = true;
            try {
                return player.isInWall();
            } finally {
                ChunkStreamer.neverWait = before;
            }
        }
    }
}
