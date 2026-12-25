package fixture.mixin;

import fixture.Scenario;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.render.window.GameWindowGLFW", remap = false)
abstract class Window {
    @Redirect(
            method = {"init", "updateWindowState"},
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V"),
            require = 2,
            allow = 2)
    private void hidden(long window) {
        if (Boolean.getBoolean("fixture.showWindow")) org.lwjgl.glfw.GLFW.glfwShowWindow(window);
    }

    @Inject(method = "update", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
    private void beforeSwap(CallbackInfo ci) {
        if (!fixture.Lifecycle.ENABLED || Scenario.active()) Scenario.step();
    }

    @Inject(
            method = "update",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V", shift = At.Shift.AFTER))
    private void afterSwap(CallbackInfo ci) {
        if (fixture.Lifecycle.ENABLED) fixture.Lifecycle.swap();
        fixture.QuitTrial.afterSwap();
    }
}
