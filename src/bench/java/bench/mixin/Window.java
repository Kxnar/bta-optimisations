package bench.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets="net.minecraft.client.render.window.GameWindowGLFW", remap=false)
abstract class Window {
    @Redirect(method={"init", "updateWindowState"}, at=@At(value="INVOKE",
            target="Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V"), require=2, allow=2)
    private void hidden(long window) {}

    @Inject(method="update", at=@At("HEAD"))
    private void frame(CallbackInfo ci) { bench.Bench.frame(); }
}
