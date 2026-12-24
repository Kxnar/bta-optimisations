package bench.mixin;

import bench.Bench;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.render.window.GameWindowGLFW", remap = false)
abstract class Window {
    @Redirect(
            method = {"init", "updateWindowState"},
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V"),
            require = 2,
            allow = 2)
    private void hidden(long window) {
        // Xwayland shows the frames of a hidden window at a rate of its own.
        if (Boolean.getBoolean("bench.vsync")) GLFW.glfwShowWindow(window);
    }

    @Inject(method = "update", at = @At("HEAD"))
    private void frame(CallbackInfo ci) {
        Bench.frame();
    }
}
