package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

/** Vulkan attachment and sampled texture. BTA uses bottom-origin coordinates,
 * so only the final swapchain blit flips the rows. */
final class VulkanTexture {
    long id, mem, view, target, sampler, bytes;
    int w, h, format, aspect, levels, layout;
    /** Changes with the content. */
    int version;

    int min = 9986, mag = 9729, u = 10497, v = 10497, max = 1000, base;
    float bias;
    boolean depth, surface;
    /** The alpha of the first level, or null once something draws to it. */
    TextureOpacity cover;

    void allocate(int width, int height, int fmt, boolean mip) {
        if (id != 0) release();
        need(
                width > 0 && height > 0 && width <= gpu.maximum && height <= gpu.maximum,
                "texture extent " + width + "x" + height);
        w = width;
        h = height;
        format = fmt;
        depth = fmt == VK_FORMAT_D32_SFLOAT;
        aspect = depth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        levels = mip ? 32 - Integer.numberOfLeadingZeros(Math.max(w, h)) : 1;
        layout = VK_IMAGE_LAYOUT_UNDEFINED;
        loose = false;
        version++;
        cover = depth ? null : new TextureOpacity(w, h);
        try (var stack = MemoryStack.stackPush()) {
            var info = VkImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(levels)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .usage(VK_IMAGE_USAGE_TRANSFER_DST_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                            | VK_IMAGE_USAGE_SAMPLED_BIT
                            | (depth
                                    ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT
                                    : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT));
            info.extent().set(w, h, 1);
            var out = stack.mallocLong(1);
            check(vkCreateImage(gpu.dev, info, null, out));
            id = out.get(0);
            var req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(gpu.dev, id, req);
            bytes = req.size();
            mem = gpu.allocate(stack, req);
            check(vkBindImageMemory(gpu.dev, id, mem, 0));
            var vi = VkImageViewCreateInfo.calloc(stack)
                    .sType$Default()
                    .image(id)
                    .format(format)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D);
            vi.subresourceRange().set(aspect, 0, levels, 0, 1);
            check(vkCreateImageView(gpu.dev, vi, null, out));
            view = target = out.get(0);
            if (levels > 1) {
                vi.subresourceRange().levelCount(1);
                check(vkCreateImageView(gpu.dev, vi, null, out));
                target = out.get(0);
            }
        }
    }

    void release() {
        waiting = 0;
        if (id == 0) return;
        gpu.endPass();
        long handle = id, allocation = mem, a = view, b = target, n = bytes;
        resetSampler();
        gpu.slot.retired.add(() -> {
            if (a != b) vkDestroyImageView(gpu.dev, b, null);
            vkDestroyImageView(gpu.dev, a, null);
            vkDestroyImage(gpu.dev, handle, null);
            vkFreeMemory(gpu.dev, allocation, null);
            gpu.account(-n);
        });
        id = view = target = mem = bytes = 0;
    }

    void resetSampler() {
        if (sampler != 0) {
            long old = sampler;
            gpu.slot.retired.add(() -> vkDestroySampler(gpu.dev, old, null));
            sampler = 0;
        }
    }

    int param(int name) {
        return switch (name) {
            case 10241 -> min;
            case 10240 -> mag;
            case 10242 -> u;
            case 10243 -> v;
            case 33084 -> base;
            case 33085 -> max;
            default -> 0;
        };
    }

    void param(int name, int value) {
        if (param(name) == value) return;
        switch (name) {
            case 10241 -> min = value;
            case 10240 -> mag = value;
            case 10242 -> u = value;
            case 10243 -> v = value;
            case 33084 -> base = value;
            case 33085 -> max = value;
            default -> {
                return;
            }
        }
        resetSampler();
    }

    /** Every sample is one texel of the first level. */
    boolean exact() {
        return mag == 9728
                && (min == 9728 || (min == 9984 || min == 9986) && base == 0 && Math.min(max, levels - 1) == 0);
    }

    static int wrap(int value) {
        return switch (value) {
            case 10497 -> VK_SAMPLER_ADDRESS_MODE_REPEAT;
            case 33648 -> VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
            case 33069 -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER;
            default -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        };
    }

    long sampler() {
        if (sampler != 0) return sampler;
        try (var stack = MemoryStack.stackPush()) {
            boolean linear = min == 9729 || min == 9985 || min == 9987;
            var info = VkSamplerCreateInfo.calloc(stack)
                    .sType$Default()
                    .minFilter(linear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .magFilter(mag == 9729 ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .mipmapMode(min >= 9986 ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(wrap(u))
                    .addressModeV(wrap(v))
                    .mipLodBias(bias)
                    .minLod(base)
                    .maxLod(min < 9984 ? base : Math.min(max, levels - 1));
            var out = stack.mallocLong(1);
            check(vkCreateSampler(gpu.dev, info, null, out));
            return sampler = out.get(0);
        }
    }

    void layout(int next) {
        if (layout != next) {
            gpu.barrier(id, aspect, 0, levels, layout, next);
            layout = next;
            loose = false;
        }
    }

    // Animated tiles come one at a time, and drivers spend far more on starting a
    // copy than on copying that little. So copies from the arena wait for the next
    // thing that has to come after them, which is a barrier in any case.
    private int[] areas;
    private int waiting;
    /** Something has been copied into it that the next copy does not wait for yet. */
    boolean loose;

    /** Get ready for a copy that may overlap earlier ones. */
    void transfer() {
        layout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        gpu.copies();
        if (loose) gpu.barrier(id, aspect, 0, levels, layout, layout);
        loose = false;
    }

    private void copy(int from, int level, int x, int y, int width, int height) {
        layout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        if (waiting == MOST || overlaps(level, x, y, width, height)) gpu.copies();
        if (waiting == 0) {
            if (loose) transfer();
            gpu.filling.add(this);
            if (areas == null) areas = new int[6 * MOST];
        }
        int at = waiting++ * 6;
        areas[at] = from;
        areas[at + 1] = level;
        areas[at + 2] = x;
        areas[at + 3] = y;
        areas[at + 4] = width;
        areas[at + 5] = height;
    }

    private static final int MOST = 128;

    private boolean overlaps(int level, int x, int y, int width, int height) {
        for (int i = 0; i < waiting * 6; i += 6)
            if (areas[i + 1] == level
                    && x < areas[i + 2] + areas[i + 4]
                    && areas[i + 2] < x + width
                    && y < areas[i + 3] + areas[i + 5]
                    && areas[i + 3] < y + height) return true;
        return false;
    }

    /** Record the copies that wait. */
    boolean fill() {
        if (waiting == 0 || id == 0) {
            waiting = 0;
            return false;
        }
        try (var stack = MemoryStack.stackPush()) {
            var list = VkBufferImageCopy.calloc(waiting, stack);
            for (int i = 0, at = 0; i < waiting; i++, at += 6) {
                var region = list.get(i).bufferOffset(areas[at]);
                region.imageSubresource().set(aspect, areas[at + 1], 0, 1);
                region.imageOffset().set(areas[at + 2], areas[at + 3], 0);
                region.imageExtent().set(areas[at + 4], areas[at + 5], 1);
            }
            vkCmdCopyBufferToImage(gpu.cmd, gpu.slot.arena.id, id, layout, list);
        }
        waiting = 0;
        loose = true;
        return true;
    }

    private VkBufferImageCopy.Buffer region(
            MemoryStack stack, int offset, int level, int x, int y, int width, int height) {
        var copies = VkBufferImageCopy.calloc(1, stack);
        var region = copies.get(0).bufferOffset(offset);
        region.imageSubresource().set(aspect, level, 0, 1);
        region.imageOffset().set(x, y, 0);
        region.imageExtent().set(width, height, 1);
        return copies;
    }

    void upload(int level, int x, int y, int width, int height, int pixelFormat, ByteBuffer data) {
        if (data == null || width <= 0 || height <= 0) return;
        need(
                level < levels
                        && x >= 0
                        && y >= 0
                        && x + width <= Math.max(1, w >> level)
                        && y + height <= Math.max(1, h >> level),
                "texture update outside mip");
        version++;
        int n = width * height * 4;
        int at = gpu.reserve(n, 16);
        ByteBuffer dst = gpu.slot.arena.mapped;
        if (pixelFormat == 6408) dst.put(at, data, data.position(), n);
        else if (pixelFormat == 6407) {
            for (int i = 0, j = data.position(); i < n; i += 4, j += 3) {
                dst.put(at + i, data.get(j))
                        .put(at + i + 1, data.get(j + 1))
                        .put(at + i + 2, data.get(j + 2))
                        .put(at + i + 3, (byte) 255);
            }
        } else throw new IllegalStateException("unsupported pixel format " + pixelFormat);
        if (level == 0 && cover != null) {
            if (pixelFormat == 6408) cover.put(x, y, width, height, data);
            else if (!cover.solid) cover = null;
        }
        copy(at, level, x, y, width, height);
    }

    void read(int level, int x, int y, int width, int height, ByteBuffer out) {
        int n = width * height * 4;
        gpu.endPass();
        var dst = gpu.buffer(n, true);
        try (var stack = MemoryStack.stackPush()) {
            layout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(gpu.cmd, id, layout, dst.id, region(stack, 0, level, x, y, width, height));
            gpu.sync();
            out.put(out.position(), dst.mapped, 0, n);
        } finally {
            dst.free();
        }
    }
}
