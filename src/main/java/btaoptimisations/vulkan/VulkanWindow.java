package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.*;
import static btaoptimisations.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.vulkan.VK13.VK_FORMAT_D32_SFLOAT;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.window.GameWindowGLFW;
import org.lwjgl.system.MemoryStack;

/** The game's window, which has no OpenGL context. */
public final class VulkanWindow {
    private VulkanWindow() {}

    static final Swapchain swapchain = new Swapchain();
    static boolean vsync;
    static int width, height;

    private static long window;
    /** The window's image for this frame, or null until something is drawn to it, and its depth. */
    private static final RenderTarget target = new RenderTarget();
    /** Whether {@link #presentEarly} has shown this frame. */
    private static boolean wasPresentedEarly;

    public static long create(int width, int height, CharSequence title, long monitor) {
        glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
        return glfwCreateWindow(width, height, title, monitor, 0);
    }

    public static void start(long handle) {
        window = handle;
        need(glfwGetWindowAttrib(handle, GLFW_CLIENT_API) == GLFW_NO_API, "The window has an OpenGL context");
        VulkanRenderer.start(window);
        OpenGlState.framebuffers.put(0, target);
        target.depth = new VulkanTexture();
        askForSize();
    }

    /** Shows what has been drawn since the last call. */
    public static void present() {
        swapchain.collectPresent();
        if (!wasPresentedEarly || target.color != null) show(false);
        wasPresentedEarly = false;
        // GLFW has told the game about a new size already. Asking it again would wait for the window system.
        if (Minecraft.getMinecraft().gameWindow instanceof GameWindowGLFW game
                && game.window == window
                && game.getWidthPixels() > 1
                && game.getHeightPixels() > 1
                && !swapchain.isOutdated()) {
            resize(game.getWidthPixels(), game.getHeightPixels());
        } else {
            askForSize();
        }
    }

    /**
     * Has {@link FrameSubmitter} show a frame that is done, while the game goes on with a tick. The next call of
     * {@link #present} still handles the window, and shows whatever a tick has drawn, such as a loading screen.
     */
    public static void presentEarly() {
        if (vsync || wasPresentedEarly || swapchain.isOutdated() || !target.isWindow() || submissions.submitter == null)
            return;
        show(true);
        wasPresentedEarly = true;
    }

    private static void show(boolean onOtherThread) {
        RenderPasses.end();
        if (!swapchain.present(target.color, onOtherThread)) submissions.finish();
        target.color = null;
        if (swapchain.picturesShown > 0) FailedStarts.hasShownPicture();
    }

    private static void askForSize() {
        try (var stack = MemoryStack.stackPush()) {
            var x = stack.ints(0);
            var y = stack.ints(0);
            glfwGetFramebufferSize(window, x, y);
            resize(x.get(0), y.get(0));
        }
    }

    private static void resize(int newWidth, int newHeight) {
        if (newWidth < 1 || newHeight < 1 || width == newWidth && height == newHeight) return;
        width = newWidth;
        height = newHeight;
        target.depth.allocate(width, height, VK_FORMAT_D32_SFLOAT, false);
        OpenGlOnVulkan.viewport(0, 0, width, height);
        OpenGlOnVulkan.scissor(0, 0, width, height);
    }

    static RenderTarget target() {
        if (target.color == null) target.color = swapchain.acquire(width, height);
        return target;
    }

    static int depthFormat() {
        return target.depth.format;
    }

    /** Whether an image of this size can be left out, by drawing to the window's instead. */
    public static boolean hasSize(int otherWidth, int otherHeight) {
        return otherWidth == width && otherHeight == height;
    }

    public static void vsync(boolean on) {
        vsync = on;
    }

    public static void close() {
        if (gpu.device == null) return;
        submissions.finish();
        swapchain.close();
        if (target.color != null && !target.isWindow()) target.color.release();
        target.depth.release();
        VulkanRenderer.close();
        System.out.println("[BTA Optimisations] Vulkan closed after " + swapchain.picturesShown + " pictures");
    }
}
