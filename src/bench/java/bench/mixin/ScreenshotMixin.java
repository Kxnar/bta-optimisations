package bench.mixin;

import bench.Pictures;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The place where the game looks whether its key for screenshots is down. The frame is complete by then. */
@Mixin(value = Minecraft.class, remap = false)
abstract class ScreenshotMixin {
    @Inject(method = "screenshotListener", at = @At("HEAD"))
    private void bench$frameIsDrawn(CallbackInfo ci) {
        Pictures.drawn();
    }
}
