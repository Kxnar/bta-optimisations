package btaoptimisations.mixin.pacing;

import btaoptimisations.pacing.LateTickView;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.EntityRendererDispatcher;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.client.render.TileEntityRenderDispatcher;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.camera.EntityCamera;
import net.minecraft.client.render.particle.ParticlePickupAnimation;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.Mob;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Draws the world while a tick is late or half done, with {@link LateTickView}. What has moved in this tick
 * already is drawn as usual, between its last two positions. Everything else has to stay where it was, or
 * it would jump back and forth.
 */
final class LateTickViewMixin {
    private LateTickViewMixin() {}

    @Mixin(value = World.class, remap = false)
    abstract static class Sky {
        @ModifyVariable(method = "getCelestialAngle", at = @At("HEAD"), argsOnly = true, allow = 1)
        private float opt$angle(float partialTicks) {
            return LateTickView.sky(partialTicks);
        }
    }

    @Mixin(value = EntityRendererDispatcher.class, remap = false)
    abstract static class Entities {
        @ModifyVariable(method = "renderEntity", at = @At("HEAD"), argsOnly = true, allow = 1)
        private float opt$entity(float partialTicks, TessellatorGeneral mesh, Entity entity) {
            return LateTickView.entity(entity, partialTicks);
        }
    }

    /** The camera goes on moving while a tick is late. */
    @Mixin(value = EntityCamera.class, remap = false)
    abstract static class Camera {
        @Shadow
        @Final
        public Mob mob;

        @ModifyReturnValue(method = "getX(F)D", at = @At("RETURN"), allow = 2)
        private double opt$x(double x) {
            return opt$ofPlayer() ? x + LateTickView.aheadX() : x;
        }

        @ModifyReturnValue(method = "getY(F)D", at = @At("RETURN"), allow = 2)
        private double opt$y(double y) {
            return opt$ofPlayer() ? y + LateTickView.aheadY() : y;
        }

        @ModifyReturnValue(method = "getZ(F)D", at = @At("RETURN"), allow = 2)
        private double opt$z(double z) {
            return opt$ofPlayer() ? z + LateTickView.aheadZ() : z;
        }

        @Unique
        private boolean opt$ofPlayer() {
            return mob == Minecraft.getMinecraft().thePlayer;
        }
    }

    @Mixin(value = WorldRenderer.class, remap = false)
    abstract static class ViewBobbing {
        @ModifyVariable(method = "setupViewBobbing", at = @At("HEAD"), argsOnly = true, allow = 1)
        private float opt$bob(float partialTicks) {
            return LateTickView.walking(partialTicks);
        }
    }

    @Mixin(value = TileEntityRenderDispatcher.class, remap = false)
    abstract static class BlockEntities {
        @ModifyVariable(
                method =
                        "renderTileEntity(Lnet/minecraft/client/render/tessellator/TessellatorGeneral;Lnet/minecraft/client/render/camera/ICamera;Lnet/minecraft/core/world/World;Lnet/minecraft/core/block/entity/TileEntity;F)V",
                at = @At("HEAD"),
                argsOnly = true,
                allow = 1)
        private float opt$tile(float partialTicks) {
            return LateTickView.blockEntity(partialTicks);
        }
    }

    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles {
        @ModifyArg(
                method = "renderParticles",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/render/particle/Particle;render(Lnet/minecraft/client/render/tessellator/TessellatorParticle;F)V"),
                allow = 1)
        private float opt$particle(float partialTicks) {
            return LateTickView.particle(partialTicks);
        }
    }

    /** An item that flies to whoever picked it up. They have moved already. */
    @Mixin(value = ParticlePickupAnimation.class, remap = false)
    abstract static class Pickups {
        @Shadow
        @Final
        private int lifeTime;

        @ModifyVariable(method = "renderLit", at = @At(value = "STORE", ordinal = 0), index = 8, allow = 1)
        private float opt$age(float time) {
            return LateTickView.particlesLate() ? Math.min(time + 1f / lifeTime, 1) : time;
        }
    }
}
