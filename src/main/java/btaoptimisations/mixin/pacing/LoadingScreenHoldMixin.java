package btaoptimisations.mixin.pacing;

import btaoptimisations.pacing.LoadingScreenHold;
import btaoptimisations.startup.RendererChoice;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.render.window.GameWindowGLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Keeps the loading screen until there is something to see, with OpenGL: a frame that is not swapped is not shown.
 * With Vulkan, {@code Swapchain} does that.
 */
@Mixin(value = GameWindowGLFW.class, remap = false)
abstract class LoadingScreenHoldMixin {
    @WrapWithCondition(
            method = "update",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"),
            allow = 1)
    private boolean opt$show(long window) {
        return RendererChoice.VULKAN || !LoadingScreenHold.isHeld();
    }
}
