package dev.kxnar.bta.mixin;

import dev.kxnar.bta.IndirectCommands;
import net.minecraft.client.render.window.GameWindowGLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=GameWindowGLFW.class,remap=false)
abstract class IndirectWindowMixin {
    @Inject(method="free",at=@At(value="INVOKE",target="Lorg/lwjgl/glfw/GLFW;glfwDestroyWindow(J)V"),allow=1)
    private void opt$dispose(CallbackInfo ci) { IndirectCommands.release(); }
}
