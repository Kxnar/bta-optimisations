package dev.kxnar.bta.mixin.vulkan;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.kxnar.bta.vulkan.OpenGlOnVulkan;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.camera.ICamera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws the sky after the ground. BTA fills the whole picture with it first and then covers most of that again.
 * Here the sky and the aurora are recorded where BTA draws them, but only reach the GPU once the solid ground is
 * there, and then only where nothing covers them. The picture is the same.
 *
 * Everything else stays in BTA's order.
 */
@Mixin(value = WorldRenderer.class, remap = false)
abstract class BackgroundLastMixin {
    @Redirect(
            method = "renderWorld",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL41;glClear(I)V"),
            allow = 1)
    private void opt$clearLater(int colourAndDepth) {
        OpenGlOnVulkan.beginBackground();
    }

    @WrapOperation(
            method = "renderWorld",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/RenderGlobal;renderSky(F)V"),
            allow = 1)
    private void opt$sky(RenderGlobal scene, float partialTick, Operation<Void> draw) {
        OpenGlOnVulkan.setAside(true);
        draw.call(scene, partialTick);
        OpenGlOnVulkan.setAside(false);
    }

    @WrapOperation(
            method = "renderWorld",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/RenderGlobal;renderAurora(Lnet/minecraft/client/render/camera/ICamera;F)V"),
            allow = 1)
    private void opt$aurora(RenderGlobal scene, ICamera camera, float partialTick, Operation<Void> draw) {
        OpenGlOnVulkan.setAside(true);
        draw.call(scene, camera, partialTick);
        OpenGlOnVulkan.setAside(false);
    }

    /** The solid ground is complete and entities are next. */
    @Inject(
            method = "renderWorld",
            at =
                    @At(
                            value = "INVOKE_STRING",
                            target = "Lnet/minecraft/core/util/debug/Debug;change(Ljava/lang/String;)V",
                            args = "ldc=entities"),
            allow = 1)
    private void opt$drawBackground(CallbackInfo ci) {
        OpenGlOnVulkan.finishBackground();
    }
}
