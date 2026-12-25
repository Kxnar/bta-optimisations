package bench.mixin;

import bench.Bench;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Minecraft.class, remap = false)
abstract class Shot {
    @Inject(method = "screenshotListener", at = @At("HEAD"))
    private void drawn(CallbackInfo ci) {
        Bench.drawn();
    }
}
