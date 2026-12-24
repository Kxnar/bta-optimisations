package bench.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = net.minecraft.client.Minecraft.class, remap = false)
abstract class Shot {
    @Inject(method = "screenshotListener", at = @At("HEAD"))
    private void drawn(CallbackInfo ci) {
        bench.Bench.drawn();
    }
}
