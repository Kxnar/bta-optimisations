package btaoptimisations.mixin.vulkan;

import net.minecraft.client.render.OpenGLHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The debug screen shows how much video memory is free. BTA asks the OpenGL driver whether it can tell, and we do not
 * have one. So we give the answer that BTA has for drivers that cannot, and it leaves out the line.
 */
@Mixin(value = OpenGLHelper.class, remap = false)
abstract class VideoMemoryMixin {
    @Inject(
            method = {"totalVRam", "availableVRam"},
            at = @At("HEAD"),
            cancellable = true,
            require = 2,
            allow = 2)
    private static void opt$unknown(CallbackInfoReturnable<Long> cir) {
        cir.setReturnValue(-1L);
    }
}
