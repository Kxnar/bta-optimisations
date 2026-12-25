package fixture.mixin;

import fixture.StreamAudit;
import net.minecraft.client.Minecraft;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

abstract class StreamWitness {
    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Clock {
        @Inject(method = "runTick", at = @At("HEAD"), allow = 1)
        private void start(CallbackInfo ci) throws Exception {
            StreamAudit.tick((Minecraft) (Object) this);
        }
    }

    @Mixin(value = World.class, remap = false)
    abstract static class Events {
        @Inject(method = "updatingLighting", at = @At("HEAD"), allow = 1)
        private void lighting(CallbackInfoReturnable<Boolean> cir) {
            StreamAudit.light((World) (Object) this);
        }

        @Inject(method = "entityJoinedWorld", at = @At("RETURN"))
        private void entity(Entity entity, CallbackInfoReturnable<Boolean> cir) {
            if (cir.getReturnValueZ()) StreamAudit.join((World) (Object) this);
        }
    }

    @org.spongepowered.asm.mixin.Pseudo
    @Mixin(targets = "dev.kxnar.bta.StreamProvider", remap = false)
    abstract static class Stage {
        @Inject(
                method = "rebuildClear",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/terrain/ChunkRenderer;rebuild(Z)Z"),
                require = 0,
                allow = 1)
        private void clearStart(CallbackInfoReturnable<Boolean> cir) throws Exception {
            StreamAudit.clear(true);
        }

        @Inject(method = "rebuildClear", at = @At("RETURN"), require = 0)
        private void clearEnd(CallbackInfoReturnable<Boolean> cir) throws Exception {
            StreamAudit.clear(false);
        }

        @Inject(
                method = "frame",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Ldev/kxnar/bta/SharedLight;accept(Lnet/minecraft/core/world/chunk/Chunk;)V"),
                allow = 1)
        private void prior(CallbackInfo ci, @com.llamalad7.mixinextras.sugar.Local(ordinal = 0) Chunk c)
                throws Exception {
            StreamAudit.stage(c, true);
        }

        @Inject(
                method = "frame",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Ldev/kxnar/bta/ColumnStage$Slot;btaopt$plan(Ldev/kxnar/bta/ColumnStage;)V",
                                shift = At.Shift.AFTER),
                allow = 1)
        private void next(CallbackInfo ci, @com.llamalad7.mixinextras.sugar.Local(ordinal = 0) Chunk c)
                throws Exception {
            StreamAudit.stage(c, false);
        }
    }

    @Mixin(value = ChunkProviderThreaded.class, remap = false)
    abstract static class Admission {
        @Inject(method = "addChunk", at = @At("HEAD"), allow = 1)
        private void opening(Chunk chunk, CallbackInfo ci) throws Exception {
            StreamAudit.begin(chunk);
        }

        @Inject(method = "addChunk", at = @At("RETURN"))
        private void inserted(Chunk chunk, CallbackInfo ci) throws Exception {
            StreamAudit.end(chunk);
        }
    }
}
