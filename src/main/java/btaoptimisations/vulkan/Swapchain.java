package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.check;
import static btaoptimisations.vulkan.VulkanDevice.gpu;
import static btaoptimisations.vulkan.VulkanDevice.need;
import static btaoptimisations.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK13.*;

import btaoptimisations.pacing.LoadingScreenHold;
import java.util.concurrent.locks.LockSupport;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkImageFormatProperties;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

/**
 * The images that the window shows one after the other. Draws go straight to them. They belong to the window system,
 * which lends them out one at a time, and new ones are needed whenever the window or a setting changes.
 */
final class Swapchain {
    private static final int NONE = -1;
    private static final long TIMEOUT_NANOS = 5_000_000_000L;

    /** VkSwapchainKHR, or 0. */
    private long handle;

    private VulkanTexture[] images;
    /** For each image a semaphore that says when all draws are done, so that it can be shown. */
    private long[] drawnSemaphores;
    /** The index of the image that is being drawn to, or {@link #NONE}. */
    private int acquired = NONE;

    private int width, height;
    private boolean vsync;
    /** It still works, or did until now, but no longer fits the window. */
    private boolean outdated;

    long picturesShown;

    boolean isOutdated() {
        return handle == 0 || outdated;
    }

    /** The image for the next frame. The last one is used again if it was not shown. */
    VulkanTexture acquire(int width, int height) {
        collectPresent();
        boolean hasSuitableImages = fits(width, height);
        if (hasSuitableImages && acquired != NONE) return images[acquired];
        try (var stack = MemoryStack.stackPush()) {
            if ((hasSuitableImages || create(stack, width, height)) && acquireNext(stack)) return images[acquired];
        }
        // The window has another size by now, but the game does not know yet. Nobody will see this frame.
        var substitute = new VulkanTexture();
        substitute.allocate(width, height, VK_FORMAT_R8G8B8A8_UNORM, false);
        return substitute;
    }

    private boolean fits(int width, int height) {
        return !isOutdated()
                && this.width == width
                && this.height == height
                && vsync == VulkanWindow.vsync
                && GammaCurve.isReadable == (GammaCurve.canBeReadable && GammaCurve.shouldBeReadable);
    }

    private boolean acquireNext(MemoryStack stack) {
        var index = stack.ints(0);
        int result = vkAcquireNextImageKHR(
                gpu.device, handle, TIMEOUT_NANOS, submissions.current().imageIsFreeSemaphore, 0, index);
        if (result == VK_ERROR_OUT_OF_DATE_KHR) {
            outdated = true;
            return false;
        }
        if (result == VK_SUBOPTIMAL_KHR) outdated = true;
        else check(result);
        acquired = index.get(0);
        images[acquired].layout = VK_IMAGE_LAYOUT_UNDEFINED;
        submissions.current().waitsForImage = true;
        return true;
    }

    /**
     * Sends off the frame and shows it.
     * @param image from {@link #acquire}, or null if nothing has been drawn
     * @param onOtherThread leaves that to {@link FrameSubmitter}. {@link #collectPresent} gets the result.
     * @return false if there was nothing to show
     */
    boolean present(VulkanTexture image, boolean onOtherThread) {
        // An image of a frame that was not shown can still be there without one of this frame.
        if (acquired == NONE || image == null) {
            if (image != null) image.release();
            return false;
        }
        need(image == images[acquired], "another image was acquired");
        if (LoadingScreenHold.isHeld()) {
            submissions.next();
            return true;
        }
        image.layout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
        int index = acquired;
        long chain = handle, drawnSemaphore = drawnSemaphores[index];
        acquired = NONE;
        if (onOtherThread) {
            submissions.sendOnOtherThread(drawnSemaphore, () -> present(gpu.queue, chain, index, drawnSemaphore));
        } else {
            submissions.send(drawnSemaphore);
            countPicture(present(gpu.queue, chain, index, drawnSemaphore));
        }
        submissions.beginNext();
        return true;
    }

    private static int present(VkQueue queue, long chain, int image, long drawnSemaphore) {
        try (var stack = MemoryStack.stackPush()) {
            var info = VkPresentInfoKHR.calloc(stack)
                    .sType$Default()
                    .pWaitSemaphores(stack.longs(drawnSemaphore))
                    .swapchainCount(1)
                    .pSwapchains(stack.longs(chain))
                    .pImageIndices(stack.ints(image));
            return vkQueuePresentKHR(queue, info);
        }
    }

    private void countPicture(int result) {
        picturesShown++;
        if (result == VK_ERROR_OUT_OF_DATE_KHR || result == VK_SUBOPTIMAL_KHR) outdated = true;
        else check(result);
    }

    /** Waits until the other thread has shown the last frame. */
    void collectPresent() {
        if (submissions.submitter != null && submissions.submitter.pending())
            countPicture(submissions.submitter.collect());
    }

    void close() {
        collectPresent();
        if (handle == 0) return;
        check(vkDeviceWaitIdle(gpu.device));
        for (var image : images) vkDestroyImageView(gpu.device, image.target, null);
        for (long semaphore : drawnSemaphores) vkDestroySemaphore(gpu.device, semaphore, null);
        vkDestroySwapchainKHR(gpu.device, handle, null);
        images = null;
        drawnSemaphores = null;
        acquired = NONE;
        handle = 0;
    }

    // ---- Making new ones.

    /** @return false if the window does not have this size, or none at all */
    private boolean create(MemoryStack stack, int width, int height) {
        close();
        var surface = VkSurfaceCapabilitiesKHR.malloc(stack);
        check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu.physical, gpu.surface, surface));
        var size = surface.currentExtent();
        if (size.width() == 0 || size.height() == 0) {
            // Minimised on Windows. Nothing waits for the screen then, so this keeps the game from running wild.
            LockSupport.parkNanos(16_000_000L);
            return false;
        }
        if (!allows(surface, width, height)) return false;
        requireFormat(stack);
        int usage = usage(stack, surface);
        need(
                (surface.supportedUsageFlags() & usage) == usage
                        && (surface.supportedCompositeAlpha() & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR) != 0
                        && surface.currentTransform() == VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR,
                "the window does not support what the renderer needs");
        boolean vsync = VulkanWindow.vsync;
        // One to show, and one for each frame that Submissions lets the game be ahead.
        int count = Math.max(vsync ? 3 : Submissions.COUNT + 1, surface.minImageCount());
        if (surface.maxImageCount() != 0) count = Math.min(count, surface.maxImageCount());
        int mode = vsync ? VK_PRESENT_MODE_FIFO_KHR : modeWithoutVsync(stack);
        var info = VkSwapchainCreateInfoKHR.calloc(stack)
                .sType$Default()
                .surface(gpu.surface)
                .minImageCount(count)
                .imageFormat(VK_FORMAT_B8G8R8A8_UNORM)
                .imageColorSpace(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                .imageExtent(extent -> extent.set(width, height))
                .imageArrayLayers(1)
                .imageUsage(usage)
                .preTransform(surface.currentTransform())
                .compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                .presentMode(mode)
                .clipped(true);
        var out = stack.mallocLong(1);
        check(vkCreateSwapchainKHR(gpu.device, info, null, out));
        handle = out.get(0);
        findImages(stack, width, height);
        this.width = width;
        this.height = height;
        this.vsync = vsync;
        outdated = false;
        System.out.println("[BTA Optimisations] Vulkan window " + width + "x" + height + ", " + images.length
                + " images, present mode " + mode);
        return true;
    }

    private static boolean allows(VkSurfaceCapabilitiesKHR surface, int width, int height) {
        var size = surface.currentExtent();
        // This is how Wayland says that the window becomes as large as the images.
        boolean canBeAnySize = size.width() == -1;
        if (!canBeAnySize) return size.width() == width && size.height() == height;
        var min = surface.minImageExtent();
        var max = surface.maxImageExtent();
        return width >= min.width() && height >= min.height() && width <= max.width() && height <= max.height();
    }

    private void requireFormat(MemoryStack stack) {
        var count = stack.ints(0);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu.physical, gpu.surface, count, null));
        var formats = VkSurfaceFormatKHR.malloc(count.get(0), stack);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu.physical, gpu.surface, count, formats));
        for (var format : formats) {
            if (format.format() == VK_FORMAT_B8G8R8A8_UNORM && format.colorSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                return;
        }
        throw new IllegalStateException("the window has no images with 8 bits per channel");
    }

    /** What the images are for, as VkImageUsageFlags. */
    private int usage(MemoryStack stack, VkSurfaceCapabilitiesKHR surface) {
        int supported = surface.supportedUsageFlags();
        int usage =
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        GammaCurve.canBeReadable = gpu.canReadTarget && (supported & VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT) != 0;
        GammaCurve.isReadable = GammaCurve.canBeReadable && GammaCurve.shouldBeReadable;
        if (!GammaCurve.isReadable) return usage;
        usage |= VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT;
        // Before GFX10, AMD's hardware compresses a colour buffer in a way that it cannot keep up while the image is
        // read. Going back and forth costs more than the pass that this saves. Images that could be storage images
        // are never compressed.
        int uncompressed = usage | VK_IMAGE_USAGE_STORAGE_BIT;
        if (!gpu.isAmd || (supported & VK_IMAGE_USAGE_STORAGE_BIT) == 0) return usage;
        int result = vkGetPhysicalDeviceImageFormatProperties(
                gpu.physical,
                VK_FORMAT_B8G8R8A8_UNORM,
                VK_IMAGE_TYPE_2D,
                VK_IMAGE_TILING_OPTIMAL,
                uncompressed,
                0,
                VkImageFormatProperties.malloc(stack));
        return result == VK_SUCCESS ? uncompressed : usage;
    }

    /** Showing each frame at once is best. Otherwise a newer frame may replace one that waits for the screen. */
    private int modeWithoutVsync(MemoryStack stack) {
        var count = stack.ints(0);
        check(vkGetPhysicalDeviceSurfacePresentModesKHR(gpu.physical, gpu.surface, count, null));
        var modes = stack.mallocInt(count.get(0));
        check(vkGetPhysicalDeviceSurfacePresentModesKHR(gpu.physical, gpu.surface, count, modes));
        int best = VK_PRESENT_MODE_FIFO_KHR;
        for (int i = 0; i < modes.capacity(); i++) {
            if (modes.get(i) == VK_PRESENT_MODE_IMMEDIATE_KHR) return VK_PRESENT_MODE_IMMEDIATE_KHR;
            if (modes.get(i) == VK_PRESENT_MODE_MAILBOX_KHR) best = VK_PRESENT_MODE_MAILBOX_KHR;
        }
        return best;
    }

    private void findImages(MemoryStack stack, int width, int height) {
        var count = stack.ints(0);
        check(vkGetSwapchainImagesKHR(gpu.device, handle, count, null));
        var handles = stack.mallocLong(count.get(0));
        check(vkGetSwapchainImagesKHR(gpu.device, handle, count, handles));
        images = new VulkanTexture[handles.capacity()];
        drawnSemaphores = new long[handles.capacity()];
        for (int i = 0; i < images.length; i++) {
            images[i] = VulkanTexture.ofWindow(stack, handles.get(i), width, height);
            drawnSemaphores[i] = gpu.createSemaphore(stack);
        }
    }
}
