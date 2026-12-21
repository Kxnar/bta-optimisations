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

    @WrapMethod(method="prepareLevel")
    private void opt$prepare(String title,Operation<Void> original) {
        boolean failed = true;
        boolean started = SpawnReads.begin(currentWorld, thePlayer) != null;
        try {
            original.call(title);
            failed = false;
            if (started) opt$spawnTicks = 2;
        } finally {
            if (failed && started) {
                opt$spawnTicks = 0;
                SpawnReads.closeActive();
            }
        }
    }
}
