package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.opengl.GL41.*;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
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

    private long memoryBytes;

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
        int most = gpu.maximum;
        need(
                width > 0 && height > 0 && width <= most && height <= most,
                "a texture cannot have " + width + "x" + height + " pixels");
        this.width = width;
        this.height = height;
        this.format = format;
        boolean isDepth = format == VK_FORMAT_D32_SFLOAT;
        aspect = isDepth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        levels = mipmaps ? 32 - Integer.numberOfLeadingZeros(Math.max(width, height)) : 1;
        layout = VK_IMAGE_LAYOUT_UNDEFINED;
        unorderedCopy = false;
        version++;
        opacity = isDepth ? null : new TextureOpacity(width, height);
        int drawnTo = isDepth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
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
                            | drawnTo);
            info.extent().set(width, height, 1);
            var out = stack.mallocLong(1);
            check(vkCreateImage(gpu.dev, info, null, out));
            id = out.get(0);
            var needed = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(gpu.dev, id, needed);
            memoryBytes = needed.size();
            memory = gpu.allocate(stack, needed);
            check(vkBindImageMemory(gpu.dev, id, memory, 0));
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
        check(vkCreateImageView(gpu.dev, info, null, out));
        return out.get(0);
    }

    /** Destroys it once no frame uses it any more. */
    void release() {
        waitingCopies.clear();
        if (id == 0) return;
        gpu.endPass();
        resetSampler();
        long image = id, itsMemory = memory, itsView = view, itsTarget = target, bytes = memoryBytes;
        gpu.slot.retired.add(() -> {
            if (itsTarget != itsView) vkDestroyImageView(gpu.dev, itsTarget, null);
            vkDestroyImageView(gpu.dev, itsView, null);
            vkDestroyImage(gpu.dev, image, null);
            vkFreeMemory(gpu.dev, itsMemory, null);
            gpu.account(-bytes);
        });
        id = view = target = memory = memoryBytes = 0;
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
        if (old != 0) gpu.slot.retired.add(() -> vkDestroySampler(gpu.dev, old, null));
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
        boolean nearest = minFilter == GL_NEAREST
                || minFilter == GL_NEAREST_MIPMAP_NEAREST
                || minFilter == GL_NEAREST_MIPMAP_LINEAR;
        boolean onlyFirstLevel = !usesMipmaps() || firstLevel == 0 && lastUsedLevel() == 0;
        return magFilter == GL_NEAREST && nearest && onlyFirstLevel;
    }

    boolean repeats() {
        return wrapX == GL_REPEAT && wrapY == GL_REPEAT;
    }

    long sampler() {
        if (sampler != 0) return sampler;
        boolean linear =
                minFilter == GL_LINEAR || minFilter == GL_LINEAR_MIPMAP_NEAREST || minFilter == GL_LINEAR_MIPMAP_LINEAR;
        boolean mixesLevels = minFilter == GL_NEAREST_MIPMAP_LINEAR || minFilter == GL_LINEAR_MIPMAP_LINEAR;
        try (var stack = MemoryStack.stackPush()) {
            var info = VkSamplerCreateInfo.calloc(stack)
                    .sType$Default()
                    .minFilter(linear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .magFilter(magFilter == GL_LINEAR ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .mipmapMode(mixesLevels ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(addressMode(wrapX))
                    .addressModeV(addressMode(wrapY))
                    .mipLodBias(mipmapBias)
                    .minLod(firstLevel)
                    .maxLod(usesMipmaps() ? lastUsedLevel() : firstLevel);
            var out = stack.mallocLong(1);
            check(vkCreateSampler(gpu.dev, info, null, out));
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

    // ---- Copies.
    //
    // Animated tiles come one at a time, and drivers spend far more on starting a copy than on copying that little. So
    // copies from the upload buffer wait until something needs the result, which takes a barrier in any case.

    /** One that waits, from an offset in the upload buffer to an area of a level. */
    private record Copy(int from, int level, int x, int y, int width, int height) {
        boolean overlaps(Copy other) {
            return level == other.level
                    && x < other.x + other.width
                    && other.x < x + width
                    && y < other.y + other.height
                    && other.y < y + height;
        }
    }

    private static final int MOST_WAITING = 128;
    private final List<Copy> waitingCopies = new ArrayList<>();
    /** Whether a copy to it has been recorded without a barrier behind it. */
    boolean unorderedCopy;

    void layout(int next) {
        if (layout == next) return;
        gpu.barrier(id, aspect, 0, levels, layout, next);
        layout = next;
        unorderedCopy = false;
    }

    /** Makes sure that a copy to it comes after all earlier ones. */
    private void prepareForCopy() {
        layout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        gpu.recordTextureCopies();
        if (unorderedCopy) gpu.barrier(id, aspect, 0, levels, layout, layout);
        unorderedCopy = false;
    }

    private void add(Copy copy) {
        layout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        boolean overlaps = false;
        for (var other : waitingCopies) overlaps |= other.overlaps(copy);
        if (overlaps || waitingCopies.size() == MOST_WAITING) gpu.recordTextureCopies();
        if (waitingCopies.isEmpty()) {
            if (unorderedCopy) prepareForCopy();
            gpu.texturesWithCopies.add(this);
        }
        waitingCopies.add(copy);
    }

    /**
     * Records the copies that wait. {@link VulkanDevice#recordTextureCopies} calls this for all textures.
     * @return whether there were any
     */
    boolean recordCopies() {
        if (waitingCopies.isEmpty() || id == 0) return false;
        try (var stack = MemoryStack.stackPush()) {
            var areas = VkBufferImageCopy.calloc(waitingCopies.size(), stack);
            for (var copy : waitingCopies) {
                describe(areas.get(), copy.from, copy.level, copy.x, copy.y, copy.width, copy.height);
            }
            vkCmdCopyBufferToImage(gpu.cmd, gpu.slot.arena.id, id, layout, areas.flip());
        }
        waitingCopies.clear();
        unorderedCopy = true;
        return true;
    }

    private void describe(VkBufferImageCopy area, int from, int level, int x, int y, int width, int height) {
        area.bufferOffset(from);
        area.imageSubresource().set(aspect, level, 0, 1);
        area.imageOffset().set(x, y, 0);
        area.imageExtent().set(width, height, 1);
    }

    /** @param pixelFormat GL_RGBA or GL_RGB, with one byte per channel */
    void upload(int level, int x, int y, int width, int height, int pixelFormat, ByteBuffer pixels) {
        if (pixels == null || width <= 0 || height <= 0) return;
        need(
                level < levels && x >= 0 && y >= 0 && x + width <= width(level) && y + height <= height(level),
                "the update of a texture does not fit into it");
        version++;
        int bytes = width * height * 4;
        int at = gpu.reserve(bytes, 16);
        ByteBuffer to = gpu.slot.arena.mapped;
        switch (pixelFormat) {
            case GL_RGBA -> to.put(at, pixels, pixels.position(), bytes);
            case GL_RGB -> {
                for (int i = 0, j = pixels.position(); i < bytes; i += 4, j += 3) {
                    to.put(at + i, pixels.get(j));
                    to.put(at + i + 1, pixels.get(j + 1));
                    to.put(at + i + 2, pixels.get(j + 2));
                    to.put(at + i + 3, (byte) 255);
                }
            }
            default -> throw new IllegalStateException("pixel format " + pixelFormat);
        }
        if (level == 0 && opacity != null) {
            if (pixelFormat == GL_RGBA) opacity.put(x, y, width, height, pixels);
            else if (!opacity.isSolid) opacity = null;
        }
        add(new Copy(at, level, x, y, width, height));
    }

    /** Waits for the GPU, and then copies four bytes per pixel to the buffer's position. */
    void read(int level, int x, int y, int width, int height, ByteBuffer out) {
        int bytes = width * height * 4;
        gpu.endPass();
        var readable = gpu.buffer(bytes, true);
        try (var stack = MemoryStack.stackPush()) {
            layout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            var area = VkBufferImageCopy.calloc(1, stack);
            describe(area.get(0), 0, level, x, y, width, height);
            vkCmdCopyImageToBuffer(gpu.cmd, id, layout, readable.id, area);
            gpu.sync();
            out.put(out.position(), readable.mapped, 0, bytes);
        } finally {
            readable.free();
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
        to.prepareForCopy();
        area.get(0).srcSubresource().set(from.aspect, 0, 0, 1);
        area.get(0).dstSubresource().set(to.aspect, 0, 0, 1);
        vkCmdBlitImage(gpu.cmd, from.id, from.layout, to.id, to.layout, area, filter);
        to.unorderedCopy = true;
    }
}
