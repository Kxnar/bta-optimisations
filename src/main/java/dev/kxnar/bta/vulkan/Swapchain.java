package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.pacing.LoadingScreenHold;
import java.util.concurrent.locks.LockSupport;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageFormatProperties;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

/** The images of the GLFW window. Acquire semaphores belong to submission
 * slots, render-finished semaphores to swapchain images. */
final class Swapchain {
    static final boolean DIRECT = !Boolean.getBoolean("btaopt.disable.swapTarget");
    private final VulkanDevice v;
    private long chain;
    private long[] images, finished;
    private VulkanTexture[] targets;
    private int acquired = -1;
    long direct, stale;
    private int width, height;
    private boolean vsync, outdated;
    long presents;

    boolean invalid() {
        return chain == 0 || outdated;
    }

    Swapchain(VulkanDevice v) {
        this.v = v;
    }

    void complete() {
        if (v.flight == null || !v.flight.pending()) return;
        int r = v.flight.collect();
        if (r == VK_ERROR_OUT_OF_DATE_KHR) {
            outdated = true;
            return;
        }
        if (r == VK_SUBOPTIMAL_KHR) outdated = true;
        else check(r);
        presents++;
        direct++;
    }

    void close() {
        complete();
        if (chain == 0) return;
        check(vkDeviceWaitIdle(v.dev));
        if (targets != null)
            for (var texture : targets) if (texture != null) vkDestroyImageView(v.dev, texture.target, null);
        targets = null;
        acquired = -1;
        if (finished != null) for (long sem : finished) vkDestroySemaphore(v.dev, sem, null);
        vkDestroySwapchainKHR(v.dev, chain, null);
        finished = null;
        chain = 0;
    }

    private boolean create(MemoryStack stack, int w, int h, boolean limit) {
        close();
        var caps = VkSurfaceCapabilitiesKHR.malloc(stack);
        check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(v.physical, v.surface, caps));
        // On Wayland the images decide how large the window is.
        boolean free = caps.currentExtent().width() == -1;
        if (!free && (caps.currentExtent().width() == 0 || caps.currentExtent().height() == 0)) {
            // A minimized Win32 surface cannot present. Bound stale-frame
            // allocations while still returning to the game loop for ticks and input.
            LockSupport.parkNanos(16_000_000L);
            return false;
        }
        if (free
                ? w < caps.minImageExtent().width()
                        || h < caps.minImageExtent().height()
                        || w > caps.maxImageExtent().width()
                        || h > caps.maxImageExtent().height()
                : caps.currentExtent().width() != w || caps.currentExtent().height() != h) return false;
        int usage = DIRECT
                ? VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT
                        | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                        | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                : VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        GammaCurve.able = DIRECT && v.local && (caps.supportedUsageFlags() & VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT) != 0;
        GammaCurve.readable = GammaCurve.able && GammaCurve.wanted;
        if (GammaCurve.readable) {
            usage |= VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT;
            // Before GFX10, AMD's hardware compresses a colour buffer in a way that it cannot keep up while
            // the image is read. Going back and forth costs more than the pass that this saves. Images that
            // could be storage images are never compressed.
            int plain = usage | VK_IMAGE_USAGE_STORAGE_BIT;
            if (v.amd
                    && (caps.supportedUsageFlags() & VK_IMAGE_USAGE_STORAGE_BIT) != 0
                    && vkGetPhysicalDeviceImageFormatProperties(
                                    v.physical,
                                    VK_FORMAT_B8G8R8A8_UNORM,
                                    VK_IMAGE_TYPE_2D,
                                    VK_IMAGE_TILING_OPTIMAL,
                                    plain,
                                    0,
                                    VkImageFormatProperties.malloc(stack))
                            == VK_SUCCESS) usage = plain;
        }
        need(
                (caps.supportedUsageFlags() & usage) == usage
                        && (caps.supportedCompositeAlpha() & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR) != 0
                        && caps.currentTransform() == VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR,
                "unsupported surface");
        var count = stack.ints(0);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(v.physical, v.surface, count, null));
        var formats = VkSurfaceFormatKHR.malloc(count.get(0), stack);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(v.physical, v.surface, count, formats));
        boolean found = false;
        for (var fmt : formats)
            if (fmt.format() == VK_FORMAT_B8G8R8A8_UNORM && fmt.colorSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                found = true;
        need(found, "BGRA8 surface required");
        int mode = VK_PRESENT_MODE_FIFO_KHR;
        if (!limit) {
            check(vkGetPhysicalDeviceSurfacePresentModesKHR(v.physical, v.surface, count, null));
            var modes = stack.mallocInt(count.get(0));
            check(vkGetPhysicalDeviceSurfacePresentModesKHR(v.physical, v.surface, count, modes));
            for (int i = 0; i < modes.capacity(); i++) {
                if (modes.get(i) == VK_PRESENT_MODE_MAILBOX_KHR) mode = VK_PRESENT_MODE_MAILBOX_KHR;
                if (modes.get(i) == VK_PRESENT_MODE_IMMEDIATE_KHR) {
                    mode = VK_PRESENT_MODE_IMMEDIATE_KHR;
                    break;
                }
            }
        }
        // One to show, and one for each frame that Device.queue lets the game be ahead.
        int n = Math.max(limit ? 3 : v.frames.length + 1, caps.minImageCount());
        if (caps.maxImageCount() != 0) n = Math.min(n, caps.maxImageCount());
        var info = VkSwapchainCreateInfoKHR.calloc(stack)
                .sType$Default()
                .surface(v.surface)
                .minImageCount(n)
                .imageFormat(VK_FORMAT_B8G8R8A8_UNORM)
                .imageColorSpace(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                .imageExtent(e -> e.set(w, h))
                .imageArrayLayers(1)
                .imageUsage(usage)
                .preTransform(caps.currentTransform())
                .compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                .presentMode(mode)
                .clipped(true);
        var out = stack.mallocLong(1);
        check(vkCreateSwapchainKHR(v.dev, info, null, out));
        chain = out.get(0);
        check(vkGetSwapchainImagesKHR(v.dev, chain, count, null));
        var handles = stack.mallocLong(count.get(0));
        check(vkGetSwapchainImagesKHR(v.dev, chain, count, handles));
        images = new long[count.get(0)];
        finished = new long[images.length];
        if (DIRECT) targets = new VulkanTexture[images.length];
        for (int i = 0; i < images.length; i++) {
            images[i] = handles.get(i);
            finished[i] = v.semaphore(stack);
            if (DIRECT) {
                var texture = new VulkanTexture();
                texture.id = images[i];
                texture.w = w;
                texture.h = h;
                texture.levels = 1;
                texture.aspect = VK_IMAGE_ASPECT_COLOR_BIT;
                texture.format = VK_FORMAT_B8G8R8A8_UNORM;
                texture.surface = true;
                var vi = VkImageViewCreateInfo.calloc(stack)
                        .sType$Default()
                        .image(texture.id)
                        .format(texture.format)
                        .viewType(VK_IMAGE_VIEW_TYPE_2D);
                vi.subresourceRange().set(texture.aspect, 0, 1, 0, 1);
                check(vkCreateImageView(v.dev, vi, null, out));
                texture.target = texture.view = out.get(0);
                targets[i] = texture;
            }
        }
        width = w;
        height = h;
        vsync = limit;
        outdated = false;
        System.out.println("VK_SWAPCHAIN " + w + "x" + h + " images=" + images.length + " mode=" + mode);
        return true;
    }

    private boolean acquire(MemoryStack stack, int w, int h) {
        complete();
        boolean limit = OpenGlOnVulkan.sync;
        if ((chain == 0
                        || w != width
                        || h != height
                        || limit != vsync
                        || outdated
                        || GammaCurve.able && GammaCurve.wanted != GammaCurve.readable)
                && !create(stack, w, h, limit)) return false;
        var index = stack.ints(0);
        long acquire = v.slot.acquire;
        long start = PROFILE ? System.nanoTime() : 0;
        int r = vkAcquireNextImageKHR(v.dev, chain, 5_000_000_000L, acquire, 0, index);
        if (PROFILE) v.acquireNs += System.nanoTime() - start;
        if (r == VK_ERROR_OUT_OF_DATE_KHR) {
            close();
            return false;
        }
        if (r == VK_SUBOPTIMAL_KHR) outdated = true;
        else check(r);
        acquired = index.get(0);
        v.waitAcquire = true;
        return true;
    }

    VulkanTexture target(int w, int h) {
        // The last frame was not shown, so this one may have its image.
        if (acquired >= 0) {
            if (w == width
                    && h == height
                    && !outdated
                    && OpenGlOnVulkan.sync == vsync
                    && GammaCurve.readable == (GammaCurve.able && GammaCurve.wanted)) return targets[acquired];
            close();
        }
        try (var stack = MemoryStack.stackPush()) {
            if (acquire(stack, w, h)) {
                VulkanTexture texture = targets[acquired];
                texture.layout = VK_IMAGE_LAYOUT_UNDEFINED;
                return texture;
            }
            // The native surface already changed size. Finish executing this
            // frame at BTA's old size while waiting for the resize callback.
            stale++;
            VulkanTexture old = new VulkanTexture();
            old.allocate(w, h, VK_FORMAT_R8G8B8A8_UNORM, false);
            return old;
        }
    }

    private void blit(MemoryStack stack, VulkanTexture target, int width, int height, int i) {
        long image = images[i];
        target.layout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        v.barrier(
                image,
                VK_IMAGE_ASPECT_COLOR_BIT,
                0,
                1,
                VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        var region = VkImageBlit.calloc(1, stack);
        var blit = region.get(0);
        blit.srcSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
        blit.dstSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
        blit.srcOffsets(0).set(0, target.h, 0);
        blit.srcOffsets(1).set(target.w, 0, 1);
        blit.dstOffsets(1).set(width, height, 1);
        vkCmdBlitImage(
                v.cmd,
                target.id,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                image,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                region,
                VK_FILTER_NEAREST);
        v.barrier(
                image,
                VK_IMAGE_ASPECT_COLOR_BIT,
                0,
                1,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
    }

    boolean present(MemoryStack stack, VulkanTexture target, int width, int height, boolean parallel) {
        if (DIRECT) {
            // A frame that nothing was drawn in has no target, but the image of a hidden one may be left.
            if (acquired < 0 || target == null) {
                if (target != null) target.release();
                return false;
            }
            need(target == targets[acquired], "present target changed");
            if (LoadingScreenHold.down()) {
                v.send(0);
                v.begin();
                return true;
            }
            target.layout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
        } else {
            if (!acquire(stack, width, height)) return false;
            blit(stack, target, width, height, acquired);
        }
        int i = acquired;
        acquired = -1;
        if (parallel) {
            v.send(finished[i], chain, i);
            v.begin();
            return true;
        }
        v.send(finished[i]);
        var info = VkPresentInfoKHR.calloc(stack)
                .sType$Default()
                .pWaitSemaphores(stack.longs(finished[i]))
                .swapchainCount(1)
                .pSwapchains(stack.longs(chain))
                .pImageIndices(stack.ints(i));
        long start = PROFILE ? System.nanoTime() : 0;
        int r = vkQueuePresentKHR(v.queue, info);
        if (PROFILE) {
            v.presentNs += System.nanoTime() - start;
            if (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR) FrameStats.presented(System.nanoTime());
        }
        v.begin();
        if (r == VK_ERROR_OUT_OF_DATE_KHR) {
            close();
            return false;
        }
        if (r == VK_SUBOPTIMAL_KHR) outdated = true;
        else check(r);
        presents++;
        if (DIRECT) direct++;
        return true;
    }
}
