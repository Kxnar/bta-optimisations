package dev.kxnar.bta.mixin;

import dev.kxnar.bta.IndirectCommands;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=Minecraft.class,remap=false)
abstract class IndirectWorldMixin {
    @Inject(method="changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V",
            at=@At("HEAD"),allow=1)
    private void opt$clearCommands(CallbackInfo ci) { IndirectCommands.release(); }
}
