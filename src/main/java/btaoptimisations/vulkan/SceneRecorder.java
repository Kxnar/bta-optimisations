package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.*;
import static btaoptimisations.vulkan.VulkanRenderer.pipelines;
import static btaoptimisations.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.vulkan.KHRPushDescriptor.vkCmdPushDescriptorSetKHR;
import static org.lwjgl.vulkan.VK13.*;

import btaoptimisations.threads.HelperThread;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearRect;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * Records the commands of a render pass on a second thread, while the game thread prepares the next draws.
 *
 * <p>Each method takes a command that is to be recorded in a moment. By then the game may have changed everything, so
 * commands only hold on to numbers and copies. Commands go over in groups, because waking a thread takes longer than
 * recording a few draws. When a pass ends, the game thread usually waits for the other one and records what is left
 * itself. Once in a submission it can go on right away, see {@link #endPassLater}.
 */
final class SceneRecorder {
    private static final boolean SECOND_THREAD = !Boolean.getBoolean("btaopt.disable.recorder");
    /** Draws that are worth waking the thread for. */
    private static final int DRAWS_PER_GROUP = 24;

    private interface Command {
        /** Whatever this takes from the stack is only valid until it returns. */
        void record(VkCommandBuffer to, MemoryStack stack);
    }

    private List<Command> commands = new ArrayList<>();
    /** The number of draws in {@link #commands}. */
    private int draws;

    private final List<Command> setAsideCommands = new ArrayList<>();
    private boolean isSettingAside;

    private ExecutorService thread;
    /** Is done once the thread has recorded everything that it was given for the current command buffer. */
    private CompletableFuture<Void> recording = CompletableFuture.completedFuture(null);
    /** The same for the first command buffer of the submission, after {@link #endPassLater}. */
    private CompletableFuture<Void> recordingFirst = recording;

    void start() {
        if (!SECOND_THREAD) return;
        thread = HelperThread.create("BTA Vulkan recorder");
        gpu.whenClosed(thread::shutdown);
    }

    private void add(Command command) {
        (isSettingAside ? setAsideCommands : commands).add(command);
    }

    private void addDraw(Command draw) {
        add(draw);
        if (!isSettingAside && ++draws >= DRAWS_PER_GROUP && isIdle()) handOver();
    }

    private boolean isIdle() {
        return recording.isDone() && recordingFirst.isDone();
    }

    private void handOver() {
        if (thread == null) return;
        var group = commands;
        var to = submissions.commands();
        commands = new ArrayList<>(group.size());
        draws = 0;
        // If something fails, everything after it fails as well, and so does whoever waits for it.
        recording = recording.thenRunAsync(() -> record(group, to), thread);
    }

    private static void record(List<Command> commands, VkCommandBuffer to) {
        try (var stack = MemoryStack.stackPush()) {
            for (var command : commands) {
                command.record(to, stack.push());
                stack.pop();
            }
        }
    }

    /** Returns once everything is in the current command buffer, except for what was set aside. */
    void finish() {
        recording.join();
        record(commands, submissions.commands());
        commands.clear();
        draws = 0;
    }

    /** The same for both command buffers of the submission. */
    void finishAll() {
        finish();
        recordingFirst.join();
    }

    /**
     * Has the thread end the pass and the command buffer, if it is still busy with them, so that nobody has to wait. What
     * follows has to go into the next command buffer of the submission.
     *
     * @return false if this has done nothing, because everything is recorded or there is no thread
     */
    boolean endPassLater() {
        if (thread == null || isSettingAside || recording.isDone()) return false;
        add((to, stack) -> {
            vkCmdEndRendering(to);
            check(vkEndCommandBuffer(to));
        });
        handOver();
        recordingFirst = recording;
        recording = CompletableFuture.completedFuture(null);
        return true;
    }

    /** Whether the following commands are to wait for {@link #addLate}. */
    void setAside(boolean on) {
        isSettingAside = on;
    }

    /** Puts everything that was set aside behind the other commands. */
    void addLate() {
        commands.addAll(setAsideCommands);
        setAsideCommands.clear();
    }

    // ---- What the next draws use.

    void pipeline(long pipeline) {
        add((to, stack) -> vkCmdBindPipeline(to, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline));
    }

    void indexBuffer(long buffer) {
        add((to, stack) -> vkCmdBindIndexBuffer(to, buffer, 0, VK_INDEX_TYPE_UINT16));
    }

    /** Vertex buffers for neighbouring locations. */
    void vertexBuffers(int firstLocation, long[] buffers, long[] offsets) {
        add((to, stack) -> vkCmdBindVertexBuffers(to, firstLocation, stack.longs(buffers), stack.longs(offsets)));
    }

    /** Changes some of the {@link ShaderBindings}. */
    void bindings(List<Binding> changed) {
        add((to, stack) -> {
            var writes = VkWriteDescriptorSet.calloc(changed.size(), stack);
            for (int i = 0; i < changed.size(); i++) changed.get(i).describe(writes.get(i), stack);
            pushBindings(to, writes);
        });
    }

    private static void pushBindings(VkCommandBuffer to, VkWriteDescriptorSet.Buffer writes) {
        vkCmdPushDescriptorSetKHR(to, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.layout, 0, writes);
    }

    interface Binding {
        void describe(VkWriteDescriptorSet to, MemoryStack stack);
    }

    /** @param type VkDescriptorType */
    record BufferBinding(int number, int type, long buffer, long offset, long size) implements Binding {
        @Override
        public void describe(VkWriteDescriptorSet to, MemoryStack stack) {
            var info = VkDescriptorBufferInfo.calloc(1, stack);
            info.get(0).set(buffer, offset, size);
            to.sType$Default()
                    .dstBinding(number)
                    .descriptorCount(1)
                    .descriptorType(type)
                    .pBufferInfo(info);
        }
    }

    /** @param type VkDescriptorType */
    record ImageBinding(int number, int type, long view, long sampler, int layout) implements Binding {
        @Override
        public void describe(VkWriteDescriptorSet to, MemoryStack stack) {
            var info = VkDescriptorImageInfo.calloc(1, stack);
            info.get(0).set(sampler, view, layout);
            to.sType$Default()
                    .dstBinding(number)
                    .descriptorCount(1)
                    .descriptorType(type)
                    .pImageInfo(info);
        }
    }

    /** @param at one of the offsets in {@link ShaderBindings} */
    void constants(int offset, float... values) {
        add((to, stack) ->
                vkCmdPushConstants(to, pipelines.layout, VK_SHADER_STAGE_FRAGMENT_BIT, offset, stack.floats(values)));
    }

    /** @param flippedHeight see {@link RenderTarget#flippedHeight} */
    void viewport(int x, int y, int width, int height, int flippedHeight) {
        add((to, stack) -> {
            var viewport = VkViewport.calloc(1, stack);
            // A negative height turns the picture around.
            if (flippedHeight > 0) viewport.get(0).set(x, flippedHeight - y, width, -height, 0, 1);
            else viewport.get(0).set(x, y, width, height, 0, 1);
            vkCmdSetViewport(to, 0, viewport);
        });
    }

    void scissor(int x, int y, int width, int height) {
        add((to, stack) -> {
            var area = VkRect2D.calloc(1, stack);
            area.get(0).offset().set(x, y);
            area.get(0).extent().set(width, height);
            vkCmdSetScissor(to, 0, area);
        });
    }

    void depthBias(float units, float slope) {
        add((to, stack) -> vkCmdSetDepthBias(to, units, 0, slope));
    }

    /** Lets the next draw read what earlier ones have written to the image. */
    void waitForImageBelow() {
        add((to, stack) -> {
            var written = VkMemoryBarrier.calloc(1, stack);
            written.get(0)
                    .sType$Default()
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_INPUT_ATTACHMENT_READ_BIT);
            vkCmdPipelineBarrier(
                    to,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                    VK_DEPENDENCY_BY_REGION_BIT,
                    written,
                    null,
                    null);
        });
    }

    // ---- Draws.

    void draw(int first, int count, int instances) {
        addDraw((to, stack) -> vkCmdDraw(to, count, instances, first, 0));
    }

    /** Draws a list of VkDrawIndexedIndirectCommand. */
    void drawList(long buffer, long offset, int count) {
        addDraw((to, stack) -> vkCmdDrawIndexedIndirect(to, buffer, offset, count, DrawList.BYTES));
    }

    /**
     * Draws terrain in some way.
     * @param takesLong whether to begin at once, and not wait for more draws
     */
    void terrain(Consumer<VkCommandBuffer> draw, boolean takesLong) {
        addDraw((to, stack) -> draw.accept(to));
        if (takesLong && !isSettingAside) handOver();
    }

    /**
     * Clears an area in the middle of a pass.
     * @param aspects VkImageAspectFlags
     */
    void clear(int aspects, float[] rgba, float depth, int x, int y, int width, int height) {
        addDraw((to, stack) -> {
            var parts = VkClearAttachment.calloc(2, stack);
            if ((aspects & VK_IMAGE_ASPECT_COLOR_BIT) != 0) {
                var part = parts.get().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT);
                part.clearValue().color().float32(stack.floats(rgba));
            }
            if ((aspects & VK_IMAGE_ASPECT_DEPTH_BIT) != 0) {
                var part = parts.get().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT);
                part.clearValue().depthStencil().depth(depth);
            }
            var area = VkClearRect.calloc(1, stack);
            area.get(0).layerCount(1).rect().offset().set(x, y);
            area.get(0).rect().extent().set(width, height);
            vkCmdClearAttachments(to, parts.flip(), area);
        });
    }

    /** Has the GPU write down when it gets here. */
    void timestamp(long queries, int index) {
        add((to, stack) -> vkCmdWriteTimestamp(to, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, index));
    }
}
