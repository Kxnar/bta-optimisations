package bench.mixin;

import bench.PortalReturn;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Repeats the camera lookup even if the loading screen draws no frames on this machine. */
@Mixin(value = Minecraft.class, remap = false)
abstract class PortalReturnMixin {
    @Inject(
            method =
                    "changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V",
            at = @At("HEAD"))
    private void bench$checkSource(CallbackInfo ci) throws ReflectiveOperationException {
        PortalReturn.checkSource();
    }
}
