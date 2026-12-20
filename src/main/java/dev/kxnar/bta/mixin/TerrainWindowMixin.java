package dev.kxnar.bta.mixin;

import dev.kxnar.bta.GpuTerrain;
import net.minecraft.client.render.window.GameWindowGLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=GameWindowGLFW.class,remap=false)
abstract class TerrainWindowMixin {
    // BTA's GLFW_VISIBLE hint is still false. Create/destroy only on the GLFW owner.
    @Inject(method="init",at=@At(value="INVOKE",target=
            "Lorg/lwjgl/opengl/GL;createCapabilities(Z)Lorg/lwjgl/opengl/GLCapabilities;",shift=At.Shift.AFTER),allow=1)
    private void opt$create(CallbackInfo ci) { GpuTerrain.open(); }

    @Inject(method="free",at=@At(value="INVOKE",target="Lorg/lwjgl/glfw/GLFW;glfwDestroyWindow(J)V"),allow=1)
    private void opt$release(CallbackInfo ci) { GpuTerrain.close(); }
}
