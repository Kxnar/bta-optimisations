package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.gpu;
import static org.lwjgl.vulkan.KHRPushDescriptor.vkCmdPushDescriptorSetKHR;
import static org.lwjgl.vulkan.VK13.*;

import btaoptimisations.mesh.VisibleSections;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * Finds the sections that the camera can see and draws their solid quads. The {@link SceneRecorder} does this on its
 * thread, while the game thread goes on with the rest of the frame.
 *
 * @param target what it draws to. A pass over it has begun.
 */
record SolidTerrainPass(
        TerrainCommands commands,
        TerrainPlanner planner,
        TerrainRegions regions,
        TerrainCamera camera,
        Pipelines pipelines,
        Target target) {
    /**
     * They only differ in their {@link ShaderFeatures}, except for the one that tests boxes.
     * @param withHoles bound before and after this pass
     * @param occlusionTest or 0 if boxes cannot be tested
     */
    record Pipelines(long withHoles, long withoutHoles, long occlusionTest) {}

    /** What it takes to continue a pass over a {@link RenderTarget}. */
    record Target(long colour, int colourLayout, long depth, int width, int height) {
        static Target of(RenderTarget target) {
            var colour = target.color;
            return new Target(colour.target, colour.layout, target.depth.target, colour.width, colour.height);
        }
    }

    void record(VkCommandBuffer to) {
        var view = VisibleSections.MAIN;
        view.update(camera.projection(), camera.view(), camera.x(), camera.y(), camera.z(), camera.isBuried());
        planner.plan(commands, view, regions, camera, pipelines.occlusionTest != 0);
        commands.upload();

        bind(to, pipelines.withoutHoles);
        draw(to, commands.solidStart, commands.solid);
        // By now, much of what is behind them is hidden. Quads with holes cannot be left out as early.
        bind(to, pipelines.withHoles);
        draw(to, commands.cutoutStart, commands.cutout);

        if (commands.tests.count == 0) return;
        testBoxes(to);
        bind(to, pipelines.withHoles);
        drawShown(to);
    }

    /** Draws the hidden sections that the tests have found to be visible. Usually that is a small part of them. */
    private void drawShown(VkCommandBuffer to) {
        int most = commands.hidden.count;
        if (most == 0) return;
        long buffer = commands.buffer(), start = (long) commands.shownStart * DrawList.BYTES;
        if (gpu.canCountDraws) {
            vkCmdDrawIndexedIndirectCount(to, buffer, start, buffer, commands.shownCountOffset(), most, DrawList.BYTES);
        } else {
            vkCmdDrawIndexedIndirect(to, buffer, start, most, DrawList.BYTES);
        }
    }

    private static void bind(VkCommandBuffer to, long pipeline) {
        vkCmdBindPipeline(to, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
    }

    /** @param first the place of the list in the buffer, in draws */
    private void draw(VkCommandBuffer to, int first, DrawList list) {
        if (list.count == 0) return;
        vkCmdDrawIndexedIndirect(to, commands.buffer(), (long) first * DrawList.BYTES, list.count, DrawList.BYTES);
    }

    private void testBoxes(VkCommandBuffer to) {
        try (var stack = MemoryStack.stackPush()) {
            var binding = VkWriteDescriptorSet.calloc(1, stack);
            new SceneRecorder.BufferBinding(
                            ShaderBindings.DRAW_LISTS,
                            VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                            commands.buffer(),
                            0,
                            VK_WHOLE_SIZE)
                    .describe(binding.get(0), stack);
            vkCmdPushDescriptorSetKHR(to, VK_PIPELINE_BIND_POINT_GRAPHICS, VulkanRenderer.pipelines.layout, 0, binding);
            bind(to, pipelines.occlusionTest);
            // The shader finds the boxes by the number of the instance.
            vkCmdDrawIndexed(to, commands.tests.count * OcclusionTests.INDICES_PER_BOX, 1, 0, 0, commands.boxesStart);
            // Draws cannot wait for something else in the middle of a pass.
            vkCmdEndRendering(to);
            waitForAnswers(to, stack);
            continuePass(to, stack);
        }
    }

    private static void waitForAnswers(VkCommandBuffer to, MemoryStack stack) {
        var written = VkMemoryBarrier.calloc(1, stack);
        written.get(0)
                .sType$Default()
                .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_INDIRECT_COMMAND_READ_BIT | VK_ACCESS_HOST_READ_BIT);
        vkCmdPipelineBarrier(
                to,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT | VK_PIPELINE_STAGE_HOST_BIT,
                0,
                written,
                null,
                null);
    }

    private void continuePass(VkCommandBuffer to, MemoryStack stack) {
        var colour = VkRenderingAttachmentInfo.calloc(1, stack);
        attachment(colour.get(0), target.colour, target.colourLayout);
        var depth = VkRenderingAttachmentInfo.calloc(stack);
        attachment(depth, target.depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        var info = VkRenderingInfo.calloc(stack)
                .sType$Default()
                .layerCount(1)
                .pColorAttachments(colour)
                .pDepthAttachment(depth);
        info.renderArea().extent().set(target.width, target.height);
        vkCmdBeginRendering(to, info);
    }

    private static void attachment(VkRenderingAttachmentInfo info, long view, int layout) {
        info.sType$Default()
                .imageView(view)
                .imageLayout(layout)
                .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
    }
}
