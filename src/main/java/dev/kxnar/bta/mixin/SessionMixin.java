package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.SpawnReads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/** Leave memory pressure and emergency recovery to the JVM and Minecraft respectively. */
@Mixin(value=Minecraft.class,remap=false)
abstract class SessionMixin {
    @Shadow public WorldClient currentWorld;

    @Redirect(method={"startWorld","shutdownMinecraftApplet",
        "changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V"},
        at=@At(value="INVOKE",target="Ljava/lang/System;gc()V"),require=3,allow=3)
    private void opt$collect() {
        if (currentWorld!=null && currentWorld.getClass()!=WorldClient.class) System.gc();
    }

    @WrapMethod(method="prepareLevel")
    private void opt$prepare(String title,Operation<Void> original) {
        try (var ignored=SpawnReads.begin(currentWorld)) { original.call(title); }
    }
}
