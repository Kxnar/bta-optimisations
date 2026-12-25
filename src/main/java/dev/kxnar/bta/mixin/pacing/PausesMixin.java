package dev.kxnar.bta.mixin.pacing;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.kxnar.bta.pacing.LateTickView;
import dev.kxnar.bta.pacing.TickSlicer;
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
import net.minecraft.core.world.SpawnerMobs;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Where a tick may stop until the next frame, and what is shown of it until it is done. */
final class PausesMixin {
    private PausesMixin() {}

    @Mixin(value = World.class, remap = false)
    abstract static class Worlds {
        @Inject(
                method = "updateEntities",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/world/World;updateEntity(Lnet/minecraft/core/entity/Entity;)V"),
                allow = 1)
        private void opt$entity(CallbackInfo ci) {
            TickSlicer.yieldPoint();
        }

        @Inject(
                method = "updateEntities",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;updateTileEntities()V"),
                allow = 1)
        private void opt$entities(CallbackInfo ci) {
            TickSlicer.entitiesDone();
        }

        @Inject(
                method = "updateTileEntities",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/block/entity/TileEntity;tick()V"),
                allow = 1)
        private void opt$tile(CallbackInfo ci) {
            TickSlicer.yieldPoint();
        }

        // The pause menu saves while it is drawn. Never save half a tick.
        @Inject(
                method = {"saveWorld", "saveWorldIndirectly"},
                at = @At("HEAD"),
                require = 2,
                allow = 2)
        private void opt$save(CallbackInfo ci) {
            TickSlicer.finish();
        }

        @Inject(method = "pauseScreenSave", at = @At("HEAD"), allow = 1)
        private void opt$pauseSave(CallbackInfoReturnable<Boolean> ci) {
            TickSlicer.finish();
        }

        @Inject(method = "updateEntityWithOptionalForce", at = @At("HEAD"), allow = 1)
        private void opt$moved(Entity entity, boolean force, CallbackInfo ci) {
            ((TickSlicer.TickStamped) entity).btaopt$lastTick(TickSlicer.tickNumber());
        }

        @Inject(
                method = "tick",
                at = {
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/SpawnerMobs;performSpawning(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/config/spawning/SpawnerConfig;)I"),
                    @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;tick()Z"),
                    @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;updateBlocksAndPlayCaveSounds()V"),
                    @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;updateSeasonAndLight()V")
                },
                require = 4,
                allow = 4)
        private void opt$part(CallbackInfo ci) {
            TickSlicer.yieldPoint();
        }

        // The time has just been advanced.
        @Inject(
                method = "tick",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;tickPendingTicks(Z)Z"),
                allow = 1)
        private void opt$clock(CallbackInfo ci) {
            TickSlicer.clockDone();
            TickSlicer.yieldPoint();
        }

        @Inject(
                method = "tickPendingTicks",
                at = @At(value = "INVOKE", target = "Ljava/util/TreeSet;first()Ljava/lang/Object;"),
                allow = 1)
        private void opt$pending(CallbackInfoReturnable<Boolean> ci) {
            TickSlicer.yieldPoint();
        }

        @Inject(
                method = "updateBlocksAndPlayCaveSounds",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;isChunkLoaded(II)Z"),
                allow = 1)
        private void opt$chunk(CallbackInfo ci) {
            TickSlicer.yieldPoint();
        }

        @ModifyVariable(method = "getCelestialAngle", at = @At("HEAD"), argsOnly = true, allow = 1)
        private float opt$angle(float part) {
            return LateTickView.sky(part);
        }
    }

    @Mixin(value = Entity.class, remap = false)
    abstract static class Entities implements TickSlicer.TickStamped {
        @Unique
        private int opt$moved;

        @Override
        public int btaopt$lastTick() {
            return opt$moved;
        }

        @Override
        public void btaopt$lastTick(int tick) {
            opt$moved = tick;
        }
    }

    @Mixin(value = SpawnerMobs.class, remap = false)
    abstract static class Spawns {
        @Inject(
                method = "performSpawning",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/world/World;isChunkLoaded(Lnet/minecraft/core/world/pos/ChunkPosc;)Z",
                                ordinal = 1),
                allow = 1)
        private static void opt$chunk(CallbackInfoReturnable<Integer> ci) {
            TickSlicer.yieldPoint();
        }
    }

    @Mixin(value = EntityRendererDispatcher.class, remap = false)
    abstract static class Actors {
        @ModifyVariable(method = "renderEntity", at = @At("HEAD"), argsOnly = true, allow = 1)
        private float opt$entity(float part, TessellatorGeneral mesh, Entity entity) {
            return LateTickView.entity(entity, part);
        }
    }

    // The camera goes on moving while a tick is late.
    @Mixin(value = EntityCamera.class, remap = false)
    abstract static class Eyes {
        @Shadow
        @Final
        public Mob mob;

        @ModifyReturnValue(method = "getX(F)D", at = @At("RETURN"), allow = 2)
        private double opt$x(double x) {
            return opt$mine() ? x + LateTickView.aheadX() : x;
        }

        @ModifyReturnValue(method = "getY(F)D", at = @At("RETURN"), allow = 2)
        private double opt$y(double y) {
            return opt$mine() ? y + LateTickView.aheadY() : y;
        }

        @ModifyReturnValue(method = "getZ(F)D", at = @At("RETURN"), allow = 2)
        private double opt$z(double z) {
            return opt$mine() ? z + LateTickView.aheadZ() : z;
        }

        @Unique
        private boolean opt$mine() {
            return mob == Minecraft.getMinecraft().thePlayer;
        }
    }

    @Mixin(value = WorldRenderer.class, remap = false)
    abstract static class Steps {
        @ModifyVariable(method = "setupViewBobbing", at = @At("HEAD"), argsOnly = true, allow = 1)
        private float opt$bob(float part) {
            return LateTickView.walking(part);
        }
    }

    @Mixin(value = TileEntityRenderDispatcher.class, remap = false)
    abstract static class Tiles {
        @ModifyVariable(
                method =
                        "renderTileEntity(Lnet/minecraft/client/render/tessellator/TessellatorGeneral;Lnet/minecraft/client/render/camera/ICamera;Lnet/minecraft/core/world/World;Lnet/minecraft/core/block/entity/TileEntity;F)V",
                at = @At("HEAD"),
                argsOnly = true,
                allow = 1)
        private float opt$tile(float part) {
            return LateTickView.blockEntity(part);
        }
    }

    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles {
        @Inject(
                method = "tick",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/particle/Particle;tick()V"),
                allow = 1)
        private void opt$pause(CallbackInfo ci) {
            TickSlicer.yieldPoint();
        }

        @ModifyArg(
                method = "renderParticles",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/render/particle/Particle;render(Lnet/minecraft/client/render/tessellator/TessellatorParticle;F)V"),
                allow = 1)
        private float opt$particle(float part) {
            return LateTickView.particle(part);
        }
    }

    // An item flying to whoever picked it up. That one has already moved.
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
