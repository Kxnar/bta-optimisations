package btaoptimisations.mixin.vulkan;

import btaoptimisations.vulkan.CloudRenderer;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.renderer.GLRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Draws fancy clouds with {@link CloudRenderer}, once BTA has worked out where and in which colour. */
@Mixin(value = RenderGlobal.class, remap = false)
abstract class CloudsMixin {
    @Shadow
    @Final
    private Minecraft mc;

    @Inject(
            method = "renderCloudsFancy",
            at =
                    @At(
                            value = "INVOKE",
                            ordinal = 0,
                            target = "Lnet/minecraft/client/render/renderer/GLRenderer;setColorMask(ZZZZ)V"),
            cancellable = true,
            allow = 1)
    private void opt$inOnePass(
            float partialTick,
            CallbackInfo ci,
            @Local(name = "xOffset") float x,
            @Local(name = "zOffset") float z,
            @Local(name = "radius") byte radius,
            @Local(name = "cloudMinY") float bottom,
            @Local(name = "noBFCMode") boolean cameraAmongClouds) {
        if (cameraAmongClouds || !CloudRenderer.draw(x, z, radius, bottom < 0)) return;
        // What BTA does after drawing them.
        GLRenderer.popFrame();
        mc.renderer.endRenderClouds(partialTick);
        ci.cancel();
    }
}
