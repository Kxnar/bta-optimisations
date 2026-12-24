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
import net.minecraft.client.sound.SoundEngine;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * What only matters for the picture must not have the game wait for a column that is
 * still being made. It sees air there, as the player does. The original generates the
 * column on the spot. Clouds ask for the one at the origin in every tick, to get a wind
 * that does not depend on it at their height.
 */
final class QuietMixin {
    private QuietMixin() {}

    @Mixin(value = RenderGlobal.class, remap = false)
    abstract static class Sky {
        @WrapMethod(method = "tick")
        private void opt$quiet(Operation<Void> run) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                run.call();
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }
    }

    @Mixin(value = WorldRenderer.class, remap = false)
    abstract static class View {
        @WrapMethod(method = "getMouseOver")
        private void opt$aim(float part, Operation<Void> run) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                run.call(part);
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }

        @WrapMethod(method = "updateRenderer")
        private void opt$rain(Operation<Void> run) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                run.call();
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }

        @WrapMethod(method = "updateCameraAndRender")
        private void opt$draw(float part, Operation<Void> run) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                run.call(part);
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }
    }

    // Both may stop for a frame, and Slices keeps the setting of a tick apart from that of the game thread.
    @Mixin(value = World.class, remap = false)
    abstract static class Glints {
        @WrapMethod(method = "randomDisplayUpdates(III)V")
        private void opt$quiet(int x, int y, int z, Operation<Void> run) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                run.call(x, y, z);
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }
    }

    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles {
        @WrapMethod(method = "tick")
        private void opt$quiet(Operation<Void> run) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                run.call();
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }
    }

    // Asks whether the player is in a cave.
    @Mixin(value = SoundEngine.class, remap = false)
    abstract static class Ears {
        @WrapMethod(method = "tick")
        private void opt$quiet(Operation<Void> run) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                run.call();
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }
    }

    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Head {
        // Has the columns around the player loaded every 30 ticks. They always are, or on their way.
        @WrapOperation(
                method = "runTick",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/world/WorldClient;joinEntityInSurroundings(Lnet/minecraft/core/entity/Entity;)V"),
                allow = 1)
        private void opt$join(WorldClient world, Entity player, Operation<Void> run) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                run.call(world, player);
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }

        @Redirect(
                method = "run",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/player/PlayerLocal;isInWall()Z"),
                allow = 1)
        private boolean opt$inside(PlayerLocal player) {
            boolean before = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = true;
            try {
                return player.isInWall();
            } finally {
                ChunkStreamer.noDemand = before;
            }
        }
    }
}
