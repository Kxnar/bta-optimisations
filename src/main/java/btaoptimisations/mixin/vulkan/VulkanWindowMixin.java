package btaoptimisations.mixin.vulkan;

import btaoptimisations.vulkan.VulkanWindow;
import net.minecraft.client.render.window.GameWindowGLFW;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GLCapabilities;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Opens the window without an OpenGL context. What BTA asks GLFW about contexts goes to {@link VulkanWindow}. */
@Mixin(value = GameWindowGLFW.class, remap = false)
abstract class VulkanWindowMixin {
    @Redirect(
            method = "init",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J"),
            allow = 1)
    private long opt$create(int width, int height, CharSequence title, long monitor, long share) {
        return VulkanWindow.create(width, height, title, monitor);
    }

    @Redirect(
            method = "init",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwMakeContextCurrent(J)V"),
            allow = 1)
    private void opt$start(long window) {
        VulkanWindow.start(window);
    }

    @Redirect(
            method = "init",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lorg/lwjgl/opengl/GL;createCapabilities(Z)Lorg/lwjgl/opengl/GLCapabilities;"),
            allow = 1)
    private GLCapabilities opt$noDriver(boolean forwardCompatible) {
        return null;
    }

    @Redirect(
            method = "init",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/OpenGLHelper;testCapabilities(Lorg/lwjgl/opengl/GLCapabilities;)V"),
            allow = 1)
    private void opt$testNothing(GLCapabilities none) {}

    /** Only decides whether BTA logs the driver's messages. */
    @Redirect(
            method = "init",
            at = @At(value = "FIELD", target = "Lorg/lwjgl/opengl/GLCapabilities;OpenGL43:Z"),
            allow = 1)
    private boolean opt$withoutMessages(GLCapabilities none) {
        return false;
    }

    @Redirect(
            method = "update",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"),
            allow = 1)
    private void opt$present(long window) {
        VulkanWindow.present();
    }

    @Redirect(
            method = "setVsync",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapInterval(I)V"),
            allow = 2)
    private void opt$vsync(int interval) {
        VulkanWindow.vsync(interval != 0);
    }

    @Redirect(
            method = "free",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwDestroyWindow(J)V"),
            allow = 1)
    private void opt$close(long window) {
        VulkanWindow.close();
        GLFW.glfwDestroyWindow(window);
    }
}
