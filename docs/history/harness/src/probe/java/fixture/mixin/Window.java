package fixture.mixin;

import fixture.Lifecycle;
import fixture.QuitTrial;
import fixture.Scenario;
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
        if (Boolean.getBoolean("fixture.showWindow")) GLFW.glfwShowWindow(window);
    }

    @Inject(method = "update", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
    private void beforeSwap(CallbackInfo ci) {
        if (!Lifecycle.ENABLED || Scenario.active()) Scenario.step();
    }

    @Inject(
            method = "update",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V", shift = At.Shift.AFTER))
    private void afterSwap(CallbackInfo ci) {
        if (Lifecycle.ENABLED) Lifecycle.swap();
        QuitTrial.afterSwap();
    }
}
