package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.*;
import static btaoptimisations.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.opengl.GL41.*;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

/** An image on the GPU, for a texture, a framebuffer or the window. */
final class VulkanTexture {
    /** VkImage and VkDeviceMemory, or 0 before {@link #allocate}. */
    long id, memory;
    /** VkImageView for shaders, with all levels, and for drawing, with the first one. */
    long view, target;

    int width, height, levels;
    /** VkFormat and VkImageAspectFlags. */
    int format, aspect;
    /** VkImageLayout, which has to fit what the GPU does with it next. */
    int layout;
    /** Whether it belongs to the {@link Swapchain}. Those are upside down compared to all others. */
    boolean isOfWindow;
    /** Changes with the content. */
    int version;
    /** The transparency of the first level, or null if that is not known because something draws to it. */
    TextureOpacity opacity;

    static VulkanTexture ofWindow(MemoryStack stack, long image, int width, int height) {
        var texture = new VulkanTexture();
        texture.id = image;
        texture.width = width;
        texture.height = height;
        texture.levels = 1;
        texture.format = VK_FORMAT_B8G8R8A8_UNORM;
        texture.aspect = VK_IMAGE_ASPECT_COLOR_BIT;
        texture.isOfWindow = true;
        texture.view = texture.target = texture.createView(stack, 1);
        return texture;
    }

    int width(int level) {
        return Math.max(1, width >> level);
    }

    int height(int level) {
        return Math.max(1, height >> level);
    }

    /** Starts anew with undefined content. */
    void allocate(int width, int height, int format, boolean mipmaps) {
        release();
        int max = gpu.maxImageSize;
        need(
                width > 0 && height > 0 && width <= max && height <= max,
                "a texture cannot have " + width + "x" + height + " pixels");
        this.width = width;
        this.height = height;
        this.format = format;
        boolean isDepth = format == VK_FORMAT_D32_SFLOAT;
        aspect = isDepth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        // Each level has half the size, down to 1. That makes as many levels as the size has bits: 9 for 256.
        levels = mipmaps ? 32 - Integer.numberOfLeadingZeros(Math.max(width, height)) : 1;
        layout = VK_IMAGE_LAYOUT_UNDEFINED;
        version++;
        opacity = isDepth ? null : new TextureOpacity(width, height);
        int attachmentUsage =
                isDepth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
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
                            | attachmentUsage);
            info.extent().set(width, height, 1);
            var out = stack.mallocLong(1);
            check(vkCreateImage(gpu.device, info, null, out));
            id = out.get(0);
            var requirements = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(gpu.device, id, requirements);
            memory = gpu.memory.allocateForImage(stack, requirements);
            check(vkBindImageMemory(gpu.device, id, memory, 0));
            view = createView(stack, levels);
            target = levels == 1 ? view : createView(stack, 1);
        }
    }

    private long createView(MemoryStack stack, int levels) {
        var info = VkImageViewCreateInfo.calloc(stack)
                .sType$Default()
                .image(id)
                .format(format)
                .viewType(VK_IMAGE_VIEW_TYPE_2D);
        info.subresourceRange().set(aspect, 0, levels, 0, 1);
        var out = stack.mallocLong(1);
        check(vkCreateImageView(gpu.device, info, null, out));
        return out.get(0);
    }

    /** Destroys it once no frame uses it any more. */
    void release() {
        copies.forget();
        if (id == 0) return;
        RenderPasses.end();
        resetSampler();
        long oldImage = id, oldMemory = memory, oldView = view, oldTarget = target;
        submissions.whenDone(() -> {
            if (oldTarget != oldView) vkDestroyImageView(gpu.device, oldTarget, null);
            vkDestroyImageView(gpu.device, oldView, null);
            vkDestroyImage(gpu.device, oldImage, null);
            vkFreeMemory(gpu.device, oldMemory, null);
        });
        id = view = target = memory = 0;
    }

    // ---- How shaders look at it.

    private int minFilter = GL_NEAREST_MIPMAP_LINEAR, magFilter = GL_LINEAR;
    private int wrapX = GL_REPEAT, wrapY = GL_REPEAT;
    private int firstLevel, lastLevel = 1000;
    private float mipmapBias;
    /** VkSampler with these settings, or 0. */
    private long sampler;

    int getParameter(int what) {
        return switch (what) {
            case GL_TEXTURE_MIN_FILTER -> minFilter;
            case GL_TEXTURE_MAG_FILTER -> magFilter;
            case GL_TEXTURE_WRAP_S -> wrapX;
            case GL_TEXTURE_WRAP_T -> wrapY;
            case GL_TEXTURE_BASE_LEVEL -> firstLevel;
            case GL_TEXTURE_MAX_LEVEL -> lastLevel;
            default -> 0;
        };
    }

    void setParameter(int what, int value) {
        if (getParameter(what) == value) return;
        switch (what) {
            case GL_TEXTURE_MIN_FILTER -> minFilter = value;
            case GL_TEXTURE_MAG_FILTER -> magFilter = value;
            case GL_TEXTURE_WRAP_S -> wrapX = value;
            case GL_TEXTURE_WRAP_T -> wrapY = value;
            case GL_TEXTURE_BASE_LEVEL -> firstLevel = value;
            case GL_TEXTURE_MAX_LEVEL -> lastLevel = value;
            default -> {
                return;
            }
        }
        resetSampler();
    }

    void setMipmapBias(float bias) {
        mipmapBias = bias;
        resetSampler();
    }

    private void resetSampler() {
        long old = sampler;
        if (old != 0) submissions.whenDone(() -> vkDestroySampler(gpu.device, old, null));
        sampler = 0;
    }

    private int lastUsedLevel() {
        return Math.min(lastLevel, levels - 1);
    }

    private boolean usesMipmaps() {
        return minFilter != GL_NEAREST && minFilter != GL_LINEAR;
    }

    boolean showsSeveralLevels() {
        return usesMipmaps() && lastUsedLevel() > firstLevel;
    }

    /** Whether shaders only get texels of the first level as they are, and never a mix of several. */
    boolean isSampledExactly() {
        boolean isNearest = minFilter == GL_NEAREST
                || minFilter == GL_NEAREST_MIPMAP_NEAREST
                || minFilter == GL_NEAREST_MIPMAP_LINEAR;
        boolean onlyFirstLevel = !usesMipmaps() || firstLevel == 0 && lastUsedLevel() == 0;
        return magFilter == GL_NEAREST && isNearest && onlyFirstLevel;
    }

    boolean repeats() {
        return wrapX == GL_REPEAT && wrapY == GL_REPEAT;
    }

    long sampler() {
        if (sampler != 0) return sampler;
        boolean isLinear =
                minFilter == GL_LINEAR || minFilter == GL_LINEAR_MIPMAP_NEAREST || minFilter == GL_LINEAR_MIPMAP_LINEAR;
        boolean mixesLevels = minFilter == GL_NEAREST_MIPMAP_LINEAR || minFilter == GL_LINEAR_MIPMAP_LINEAR;
        try (var stack = MemoryStack.stackPush()) {
            var info = VkSamplerCreateInfo.calloc(stack)
                    .sType$Default()
                    .minFilter(isLinear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .magFilter(magFilter == GL_LINEAR ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .mipmapMode(mixesLevels ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(addressMode(wrapX))
                    .addressModeV(addressMode(wrapY))
                    .mipLodBias(mipmapBias)
                    .minLod(firstLevel)
                    .maxLod(usesMipmaps() ? lastUsedLevel() : firstLevel);
            var out = stack.mallocLong(1);
            check(vkCreateSampler(gpu.device, info, null, out));
            return sampler = out.get(0);
        }
    }

    private static int addressMode(int wrap) {
        return switch (wrap) {
            case GL_REPEAT -> VK_SAMPLER_ADDRESS_MODE_REPEAT;
            case GL_MIRRORED_REPEAT -> VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
            case GL_CLAMP_TO_BORDER -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER;
            default -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        };
    }

    // ---- Content.

    final TextureCopies copies = new TextureCopies(this);

    /** @param next VkImageLayout */
    void layout(int next) {
        if (layout != next) barrier(next);
    }

    /** Has later commands wait for earlier ones that use this. */
    void barrier() {
        barrier(layout);
    }

    private void barrier(int next) {
        Barriers.image(this, next);
        copies.afterBarrier();
    }

    /** Describes a copy between a buffer and an area of a level. */
    void describe(VkBufferImageCopy copy, int offset, int level, int x, int y, int width, int height) {
        copy.bufferOffset(offset);
        copy.imageSubresource().set(aspect, level, 0, 1);
        copy.imageOffset().set(x, y, 0);
        copy.imageExtent().set(width, height, 1);
    }

    /** @param pixelFormat GL_RGBA or GL_RGB, with one byte per channel */
    void upload(int level, int x, int y, int width, int height, int pixelFormat, ByteBuffer pixels) {
        if (pixels == null || width <= 0 || height <= 0) return;
        need(
                level < levels && x >= 0 && y >= 0 && x + width <= width(level) && y + height <= height(level),
                "the update of a texture does not fit into it");
        version++;
        int bytes = width * height * 4;
        int offset = submissions.reserve(bytes, 16);
        ByteBuffer out = submissions.data();
        switch (pixelFormat) {
            case GL_RGBA -> out.put(offset, pixels, pixels.position(), bytes);
            case GL_RGB -> {
                for (int rgba = offset, rgb = pixels.position(); rgba < offset + bytes; rgba += 4, rgb += 3) {
                    out.put(rgba, pixels.get(rgb));
                    out.put(rgba + 1, pixels.get(rgb + 1));
                    out.put(rgba + 2, pixels.get(rgb + 2));
                    out.put(rgba + 3, (byte) 255);
                }
            }
            default -> throw new IllegalStateException("pixel format " + pixelFormat);
        }
        if (level == 0 && opacity != null) {
            if (pixelFormat == GL_RGBA) opacity.put(x, y, width, height, pixels);
            else if (!opacity.isSolid) opacity = null;
        }
        copies.add(offset, level, x, y, width, height);
    }

    /** Waits for the GPU, and then copies four bytes per pixel to the buffer's position. */
    void read(int level, int x, int y, int width, int height, ByteBuffer out) {
        int bytes = width * height * 4;
        RenderPasses.end();
        var copy = gpu.memory.createMapped(bytes);
        try (var stack = MemoryStack.stackPush()) {
            layout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            var area = VkBufferImageCopy.calloc(1, stack);
            describe(area.get(0), 0, level, x, y, width, height);
            vkCmdCopyImageToBuffer(submissions.commands(), id, layout, copy.id, area);
            submissions.finish();
            out.put(out.position(), copy.mapped, 0, bytes);
        } finally {
            copy.free();
        }
    }

    /**
     * Copies from one image to another with another size, if both are there.
     * @param area this fills in all but the corners
     */
    static void blit(VulkanTexture from, VulkanTexture to, VkImageBlit.Buffer area, int filter) {
        if (from == null || to == null) return;
        need(from != to, "a blit cannot read what it writes");
        to.opacity = null;
        from.layout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        to.copies.prepareForWrite();
        area.get(0).srcSubresource().set(from.aspect, 0, 0, 1);
        area.get(0).dstSubresource().set(to.aspect, 0, 0, 1);
        vkCmdBlitImage(submissions.commands(), from.id, from.layout, to.id, to.layout, area, filter);
    }
}
