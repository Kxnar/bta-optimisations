package btaoptimisations.mixin.pacing;

import btaoptimisations.pacing.LateTickView;
import btaoptimisations.pacing.TickSlicer;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.SpawnerMobs;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Where a tick may pause until the next frame ({@link TickSlicer#yieldPoint}): before each entity, block entity,
 * scheduled tick, column with random ticks, column with new monsters and particle, and between the parts of a
 * tick. Nothing may be drawn or saved from the middle of one of these.
 */
final class TickPausesMixin {
    private TickPausesMixin() {}

    @Mixin(value = World.class, remap = false)
    abstract static class Ticks {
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

        /** The pause menu saves while it is drawn. */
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

        /** The time has just been advanced. */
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
    }

    /** In which tick each entity has moved last, which {@link LateTickView} has to know. */
    @Mixin(value = Entity.class, remap = false)
    abstract static class LastTick implements TickSlicer.TickStamped {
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
    abstract static class Spawning {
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

    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles {
        @Inject(
                method = "tick",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/particle/Particle;tick()V"),
                allow = 1)
        private void opt$pause(CallbackInfo ci) {
            TickSlicer.yieldPoint();
        }
    }
}
