package bench.mixin;

import bench.Bench;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Runs the benchmark at the start of every frame, and keeps its window hidden. */
@Mixin(targets = "net.minecraft.client.render.window.GameWindowGLFW", remap = false)
abstract class WindowMixin {
    @Redirect(
            method = {"init", "updateWindowState"},
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V"),
            require = 2,
            allow = 2)
    private void bench$keepHidden(long window) {
        // With vsync it has to be visible, or Xwayland shows its frames at some other rate.
        if (Boolean.getBoolean("bench.vsync")) GLFW.glfwShowWindow(window);
    }

    @Inject(method = "update", at = @At("HEAD"))
    private void bench$frame(CallbackInfo ci) {
        Bench.frame();
    }
}
