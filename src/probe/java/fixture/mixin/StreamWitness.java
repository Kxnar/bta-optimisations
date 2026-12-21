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
    @Mixin(value=Minecraft.class,remap=false)
    static abstract class Clock {
        @Inject(method="runTick",at=@At("HEAD"),allow=1)
        private void start(CallbackInfo ci) throws Exception {
            StreamAudit.tick((Minecraft)(Object)this);
        }
    }

    @Mixin(value=World.class,remap=false)
    static abstract class Events {
        @Inject(method="updatingLighting",at=@At("HEAD"),allow=1)
        private void lighting(CallbackInfoReturnable<Boolean> cir) { StreamAudit.light((World)(Object)this); }

        @Inject(method="entityJoinedWorld",at=@At("RETURN"))
        private void entity(Entity entity,CallbackInfoReturnable<Boolean> cir) {
            if (cir.getReturnValueZ()) StreamAudit.join((World)(Object)this);
        }
    }

    @Mixin(value=ChunkProviderThreaded.class,remap=false)
    static abstract class Admission {
        @Inject(method="addChunk",at=@At("HEAD"),allow=1)
        private void opening(Chunk chunk,CallbackInfo ci) throws Exception { StreamAudit.begin(chunk); }
        @Inject(method="addChunk",at=@At("RETURN"))
        private void inserted(Chunk chunk,CallbackInfo ci) throws Exception { StreamAudit.end(chunk); }
    }
}
