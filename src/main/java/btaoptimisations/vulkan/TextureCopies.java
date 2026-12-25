package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.vulkan.VK13.*;

import java.util.ArrayList;
import java.util.List;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;

/**
 * Copies from the upload buffer to a texture.
 *
 * <p>Animated tiles come one at a time, and drivers spend far more on starting a copy than on copying that little. So
 * copies wait until something needs the result, which takes a barrier in any case.
 */
final class TextureCopies {
    private static final int MAX_WAITING = 128;
    /** Textures with copies that wait. */
    private static final List<VulkanTexture> textures = new ArrayList<>();

    /** From an offset in the upload buffer to an area of a level. */
    private record Copy(int from, int level, int x, int y, int width, int height) {
        boolean overlaps(Copy other) {
            return level == other.level
                    && x < other.x + other.width
                    && other.x < x + width
                    && y < other.y + other.height
                    && other.y < y + height;
        }
    }

    private final VulkanTexture texture;
    private final List<Copy> waiting = new ArrayList<>();
    /** Whether a copy to the texture has been recorded without a barrier behind it. */
    private boolean needsBarrier;

    TextureCopies(VulkanTexture texture) {
        this.texture = texture;
    }

    /** Has to be called when the texture has had a barrier. */
    void afterBarrier() {
        needsBarrier = false;
    }

    /** Has to be called before the texture is destroyed. */
    void forget() {
        waiting.clear();
        textures.remove(texture);
        needsBarrier = false;
    }

    void add(int from, int level, int x, int y, int width, int height) {
        texture.layout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        var copy = new Copy(from, level, x, y, width, height);
        boolean overlaps = false;
        for (var other : waiting) overlaps |= other.overlaps(copy);
        if (overlaps || waiting.size() == MAX_WAITING) recordAll();
        if (waiting.isEmpty()) {
            if (needsBarrier) texture.barrier();
            textures.add(texture);
        }
        waiting.add(copy);
    }

    /** Makes sure that a command which writes to the texture comes after all copies until now. */
    void prepareForWrite() {
        texture.layout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        recordAll();
        if (needsBarrier) texture.barrier();
        needsBarrier = true;
    }

    private void record() {
        if (waiting.isEmpty()) return;
        try (var stack = MemoryStack.stackPush()) {
            var areas = VkBufferImageCopy.calloc(waiting.size(), stack);
            for (var copy : waiting) {
                texture.describe(areas.get(), copy.from, copy.level, copy.x, copy.y, copy.width, copy.height);
            }
            vkCmdCopyBufferToImage(
                    submissions.commands(), submissions.uploads().id, texture.id, texture.layout, areas.flip());
        }
        waiting.clear();
        needsBarrier = true;
    }

    /** Records all copies that wait, for all textures. */
    static void recordAll() {
        if (textures.isEmpty()) return;
        RenderPasses.end();
        for (var texture : textures) texture.copies.record();
        textures.clear();
    }

    /** The same, and then gets the textures ready for shaders with one barrier. */
    static void finishAll() {
        if (textures.isEmpty()) return;
        var written = List.copyOf(textures);
        recordAll();
        Barriers.images(written, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        for (var texture : written) texture.copies.afterBarrier();
    }
}
