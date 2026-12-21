package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.ResidentTerrain;
import net.minecraft.client.render.window.GameWindowGLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=GameWindowGLFW.class,remap=false)
abstract class ResidentWindowMixin {
    @Redirect(method="update",at=@At(value="INVOKE",target="Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"),allow=1)
    private void opt$present(long window) {
        if (!dev.kxnar.bta.mesh.LiveTerrain.present(window)) org.lwjgl.glfw.GLFW.glfwSwapBuffers(window);
    }

    @Inject(method="free",at=@At(value="INVOKE",target="Lorg/lwjgl/glfw/GLFW;glfwDestroyWindow(J)V"),allow=1)
    private void opt$releaseUpload(CallbackInfo ci) { ResidentTerrain.shutdown(); }
}
