package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.VK13.*;

import java.util.List;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;

/**
 * The GPU works on many commands at once. A barrier has it finish the earlier ones before it starts with the later ones.
 * An image also has a layout, which has to fit what it is used for and changes in a barrier. So its layouts before and
 * after tell which commands have to wait for which.
 */
final class Barriers {
    private Barriers() {}

    private static final int SHADERS = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
            | VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT
            | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;

    /** @param layout VkImageLayout. The same one as before only makes later commands wait. */
    static void image(VulkanTexture texture, int layout) {
        images(List.of(texture), layout);
    }

    /** Transitions textures for shader sampling across all graphics shader stages in one barrier. */
    static void forShaders(List<VulkanTexture> textures) {
        images(textures, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        for (int i = 0; i < textures.size(); i++) textures.get(i).copies.afterBarrier();
    }

    static void images(List<VulkanTexture> textures, int layout) {
        if (textures.isEmpty()) return;
        RenderPasses.end();
        TextureCopies.recordAll();
        try (var stack = MemoryStack.stackPush()) {
            var barriers = VkImageMemoryBarrier.calloc(textures.size(), stack);
            int earlierStages = 0;
            for (int i = 0; i < textures.size(); i++) {
                var texture = textures.get(i);
                int old = texture.layout;
                var barrier = barriers.get(i)
                        .sType$Default()
                        .image(texture.id)
                        .oldLayout(old)
                        .newLayout(layout)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .srcAccessMask(accessOf(old))
                        .dstAccessMask(accessOf(layout));
                barrier.subresourceRange().set(texture.aspect, 0, texture.levels, 0, 1);
                // An image of the window has no layout at first. The submission waits for its semaphore before the
                // stages that use it, so waiting for those same stages here also waits for the image.
                earlierStages |= stagesOf(old == VK_IMAGE_LAYOUT_UNDEFINED ? layout : old);
                texture.layout = layout;
            }
            vkCmdPipelineBarrier(submissions.commands(), earlierStages, stagesOf(layout), 0, null, null, barriers);
        }
    }

    /**
     * Transitions color and/or depth attachments in one barrier before starting a render pass.
     * When an attachment is discarded or cleared, {@code oldLayout} is {@code VK_IMAGE_LAYOUT_UNDEFINED} so the driver
     * does not need to preserve prior compressed metadata, while still synchronizing against earlier stages.
     */
    static void attachments(
            MemoryStack stack,
            VulkanTexture color,
            int colorLayout,
            boolean discardColor,
            VulkanTexture depth,
            int depthLayout,
            boolean discardDepth) {
        int count = (color != null ? 1 : 0) + (depth != null ? 1 : 0);
        if (count == 0) return;
        var barriers = VkImageMemoryBarrier.calloc(count, stack);
        int srcStages = 0, dstStages = 0, index = 0;
        if (color != null) {
            int old = color.layout;
            fillAttachmentBarrier(barriers.get(index++), color, old, colorLayout, discardColor);
            srcStages |= stagesOf(old == VK_IMAGE_LAYOUT_UNDEFINED ? colorLayout : old);
            dstStages |= stagesOf(colorLayout);
            color.layout = colorLayout;
            color.copies.afterBarrier();
        }
        if (depth != null) {
            int old = depth.layout;
            fillAttachmentBarrier(barriers.get(index), depth, old, depthLayout, discardDepth);
            srcStages |= stagesOf(old == VK_IMAGE_LAYOUT_UNDEFINED ? depthLayout : old);
            dstStages |= stagesOf(depthLayout);
            depth.layout = depthLayout;
            depth.copies.afterBarrier();
        }
        vkCmdPipelineBarrier(submissions.commands(), srcStages, dstStages, 0, null, null, barriers);
    }

    private static void fillAttachmentBarrier(
            VkImageMemoryBarrier barrier, VulkanTexture texture, int old, int layout, boolean discard) {
        barrier.sType$Default()
                .image(texture.id)
                .oldLayout(discard ? VK_IMAGE_LAYOUT_UNDEFINED : old)
                .newLayout(layout)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .srcAccessMask(accessOf(old))
                .dstAccessMask(accessOf(layout));
        barrier.subresourceRange().set(texture.aspect, 0, texture.levels, 0, 1);
    }

    /** For all buffers and all commands. */
    static void buffers() {
        RenderPasses.end();
        TextureCopies.recordAll();
        try (var stack = MemoryStack.stackPush()) {
            int anything = VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_MEMORY_READ_BIT;
            var barrier = VkMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default().srcAccessMask(anything).dstAccessMask(anything);
            int allStages = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
            vkCmdPipelineBarrier(submissions.commands(), allStages, allStages, 0, barrier, null, null);
        }
    }

    /** Which parts of the GPU use an image in this layout, as VkPipelineStageFlags. */
    private static int stagesOf(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL ->
                VK_PIPELINE_STAGE_TRANSFER_BIT;
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, GammaCurve.LAYOUT ->
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
                VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> SHADERS;
            case VK_IMAGE_LAYOUT_PRESENT_SRC_KHR -> VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT;
            default -> throw new IllegalStateException("unknown image layout " + layout);
        };
    }

    /** What they do with it, as VkAccessFlags. */
    private static int accessOf(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR -> 0;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK_ACCESS_TRANSFER_READ_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL -> VK_ACCESS_TRANSFER_WRITE_BIT;
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, GammaCurve.LAYOUT ->
                VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
                VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> VK_ACCESS_SHADER_READ_BIT;
            default -> throw new IllegalStateException("unknown image layout " + layout);
        };
    }
}
