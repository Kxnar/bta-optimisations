package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.kxnar.bta.Slices;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.*;
import net.minecraft.client.render.camera.EntityCamera;
import net.minecraft.client.render.particle.ParticlePickupAnimation;
import net.minecraft.core.entity.*;
import net.minecraft.core.world.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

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
            Slices.pause();
        }

        @Inject(
                method = "updateEntities",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;updateTileEntities()V"),
                allow = 1)
        private void opt$entities(CallbackInfo ci) {
            Slices.entitiesDone();
        }

        @Inject(
                method = "updateTileEntities",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/block/entity/TileEntity;tick()V"),
                allow = 1)
        private void opt$tile(CallbackInfo ci) {
            Slices.pause();
        }

        // The pause menu saves while it is drawn. Never save half a tick.
        @Inject(
                method = {"saveWorld", "saveWorldIndirectly"},
                at = @At("HEAD"),
                require = 2,
                allow = 2)
        private void opt$save(CallbackInfo ci) {
            Slices.finish();
        }

        @Inject(method = "pauseScreenSave", at = @At("HEAD"), allow = 1)
        private void opt$pauseSave(CallbackInfoReturnable<Boolean> ci) {
            Slices.finish();
        }

        @Inject(method = "updateEntityWithOptionalForce", at = @At("HEAD"), allow = 1)
        private void opt$moved(Entity entity, boolean force, CallbackInfo ci) {
            ((Slices.Moved) entity).btaopt$moved(Slices.tick());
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
            Slices.pause();
        }

        // The time has just been advanced.
        @Inject(
                method = "tick",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;tickPendingTicks(Z)Z"),
                allow = 1)
        private void opt$clock(CallbackInfo ci) {
            Slices.clockDone();
            Slices.pause();
        }

        @Inject(
                method = "tickPendingTicks",
                at = @At(value = "INVOKE", target = "Ljava/util/TreeSet;first()Ljava/lang/Object;"),
                allow = 1)
        private void opt$pending(CallbackInfoReturnable<Boolean> ci) {
            Slices.pause();
        }

        @Inject(
                method = "updateBlocksAndPlayCaveSounds",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;isChunkLoaded(II)Z"),
                allow = 1)
        private void opt$chunk(CallbackInfo ci) {
            Slices.pause();
        }

        @ModifyVariable(method = "getCelestialAngle", at = @At("HEAD"), argsOnly = true, allow = 1)
        private float opt$angle(float part) {
            return Slices.clock(part);
        }
    }

    @Mixin(value = Entity.class, remap = false)
    abstract static class Entities implements Slices.Moved {
        @Unique
        private int opt$moved;

        @Override
        public int btaopt$moved() {
            return opt$moved;
        }

        @Override
        public void btaopt$moved(int tick) {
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
            Slices.pause();
        }
    }

    @Mixin(value = EntityRendererDispatcher.class, remap = false)
    abstract static class Actors {
        @ModifyVariable(method = "renderEntity", at = @At("HEAD"), argsOnly = true, allow = 1)
        private float opt$entity(
                float part, net.minecraft.client.render.tessellator.TessellatorGeneral mesh, Entity entity) {
            return Slices.entity(entity, part);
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
            return opt$mine() ? x + Slices.aheadX() : x;
        }

        @ModifyReturnValue(method = "getY(F)D", at = @At("RETURN"), allow = 2)
        private double opt$y(double y) {
            return opt$mine() ? y + Slices.aheadY() : y;
        }

        @ModifyReturnValue(method = "getZ(F)D", at = @At("RETURN"), allow = 2)
        private double opt$z(double z) {
            return opt$mine() ? z + Slices.aheadZ() : z;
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
            return Slices.sway(part);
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
            return Slices.tile(part);
        }
    }

    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles {
        @Inject(
                method = "tick",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/particle/Particle;tick()V"),
                allow = 1)
        private void opt$pause(CallbackInfo ci) {
            Slices.pause();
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
            return Slices.particle(part);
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
            return Slices.late() ? Math.min(time + 1f / lifeTime, 1) : time;
        }
    }
}
