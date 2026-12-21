package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.SpawnReads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leave memory pressure and emergency recovery to the JVM and Minecraft respectively. */
@Mixin(value=Minecraft.class,remap=false)
abstract class SessionMixin {
    @Shadow public WorldClient currentWorld;
    @Shadow public net.minecraft.client.entity.player.PlayerLocal thePlayer;
    @Unique private int opt$spawnTicks;
    @Shadow public volatile boolean isGamePaused;

    @Inject(method="run",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/world/WorldClient;updatingLighting()Z"),allow=1)
    private void opt$advance(CallbackInfo ci) {
        if (isGamePaused || thePlayer==null || currentWorld.isClientSide) return;
        var provider=currentWorld.getChunkProvider();
        if (dev.kxnar.bta.FrameStream.INSERT && provider instanceof dev.kxnar.bta.FrameStream stream)
            stream.btaopt$publish();
        else if (provider instanceof dev.kxnar.bta.StreamProvider local) local.frame();
    }


    @Redirect(method={"startWorld","shutdownMinecraftApplet",
        "changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V"},
        at=@At(value="INVOKE",target="Ljava/lang/System;gc()V"),require=3,allow=3)
    private void opt$collect() {
        if (currentWorld!=null && currentWorld.getClass()!=WorldClient.class) System.gc();
    }

    @Inject(method={"changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V",
            "shutdownMinecraftApplet"}, at=@At("HEAD"), require=2, allow=2)
    private void opt$closeSpawnReadsOnTransition(CallbackInfo ci) {
        if (opt$spawnTicks != 0) {
            opt$spawnTicks = 0;
            SpawnReads.closeActive();
        }
    }

    // Close the 7x7 verified prefetch scope at 20 Hz (after 2 ticks, past Frame 1)
    // instead of injecting into the 1000+ FPS Minecraft.run() hot loop.
    @Inject(method="runTick", at=@At("RETURN"), allow=1)
    private void opt$closeSpawnReadsAfterTick(CallbackInfo ci) {
        if (opt$spawnTicks > 0 && --opt$spawnTicks == 0) {
            SpawnReads.closeActive();
        }
    }

    // During local entry with no player the forced 5x5 is the only
    // admissible square. Preserve progress, previously loaded hits, all
    // real requests and the complete post-prepare light and tick barriers.
    @Redirect(method="prepareLevel",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/world/WorldClient;getBlockId(III)I"),allow=1)
    private int opt$spawnColumn(WorldClient world,int x,int y,int z) {
        if (thePlayer==null && world.getChunkProvider() instanceof dev.kxnar.bta.FrameStream stream
                && stream.btaopt$emptyProbe(x>>4,z>>4)) return 0;
        return world.getBlockId(x,y,z);
    }

    @Inject(method="prepareLevel",at=@At(value="INVOKE",target=
            "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;setCurrentChunkOver(II)V",
            shift=At.Shift.AFTER),allow=1)
    private void opt$entry(String title,CallbackInfo ci) {
        if (thePlayer==null && currentWorld.getChunkProvider() instanceof dev.kxnar.bta.StreamProvider provider)
            provider.beginEntry();
    }

    @WrapMethod(method="prepareLevel")
    private void opt$prepare(String title,Operation<Void> original) {
        boolean failed = true;
        SpawnReads reads=SpawnReads.begin(currentWorld,thePlayer);
        boolean started=reads!=null;
        try {
            if (!dev.kxnar.bta.SpawnSession.prepare((Minecraft)(Object)this,title,reads)) original.call(title);
            failed = false;
            if (started) opt$spawnTicks = 2;
        } finally {
            if (currentWorld!=null && currentWorld.getChunkProvider() instanceof dev.kxnar.bta.StreamProvider provider)
                provider.endEntry();
            if (failed && started) {
                opt$spawnTicks = 0;
                SpawnReads.closeActive();
            }
        }
    }
}
