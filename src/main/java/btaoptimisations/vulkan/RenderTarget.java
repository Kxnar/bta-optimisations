package btaoptimisations.vulkan;

/** The images of an OpenGL framebuffer. Either can be missing. */
final class RenderTarget {
    VulkanTexture color, depth;

    /** The image that decides how large the target is. */
    VulkanTexture main() {
        return color != null ? color : depth;
    }

    /** Whether draws to it are shown without another pass in between. */
    boolean isWindow() {
        return color != null && color.isOfWindow;
    }

    /**
     * The height of the window's image, or 0 for all others. OpenGL counts rows from the bottom and Vulkan from the
     * top. That only matters where a person looks at the result, so other images are simply upside down.
     */
    int flippedHeight() {
        return isWindow() ? color.height : 0;
    }
}
