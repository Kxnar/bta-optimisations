package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.VK13.*;

import java.util.ArrayList;
import java.util.List;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;

/** Commands that go to the GPU together, and the data that they need. {@link Submissions} uses each one again and again. */
final class Submission {
    /** Room for data. Most frames need less than 2 MB, but one may have to load all textures. */
    private static final int UPLOAD_BYTES = 32 * GpuMemory.MEGABYTE;

    private static final long TIMEOUT_NANOS = 10_000_000_000L;

    final VkCommandBuffer commands;
    /** Data that the game writes and the GPU reads, and how much of the space is taken. */
    final GpuBuffer uploads;

    int used;
    /** A VkFence that says when the GPU is done. */
    final long fence;
    /** A VkSemaphore that says when the window's image can be drawn to, and whether to wait for that. */
    final long imageIsFreeSemaphore;

    boolean waitsForImage;
    /** What to do once the GPU is done. */
    final List<Runnable> whenDone = new ArrayList<>();
    /** Null without the option vkProfile. */
    final FrameTimes times;

    /** Whether it has been sent off, and nobody has found out yet that it is done. */
    private boolean isSent;

    Submission(MemoryStack stack) {
        var out = stack.mallocLong(1);
        // Another thread may still be sending off the last submission while the game records this one. So they cannot
        // share a pool.
        var poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                .sType$Default()
                .queueFamilyIndex(gpu.queueFamily)
                .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
        check(vkCreateCommandPool(gpu.device, poolInfo, null, out));
        long pool = out.get(0);
        gpu.whenClosed(() -> vkDestroyCommandPool(gpu.device, pool, null));
        var info = VkCommandBufferAllocateInfo.calloc(stack)
                .sType$Default()
                .commandPool(pool)
                .commandBufferCount(1);
        var buffer = stack.mallocPointer(1);
        check(vkAllocateCommandBuffers(gpu.device, info, buffer));
        commands = new VkCommandBuffer(buffer.get(0), gpu.device);

        check(vkCreateFence(gpu.device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, out));
        fence = out.get(0);
        gpu.whenClosed(() -> vkDestroyFence(gpu.device, fence, null));
        imageIsFreeSemaphore = gpu.createSemaphore(stack);
        gpu.whenClosed(() -> vkDestroySemaphore(gpu.device, imageIsFreeSemaphore, null));
        uploads = gpu.memory.createMapped(UPLOAD_BYTES);
        gpu.whenClosed(uploads::free);
        times = PROFILE && gpu.clockMask != 0 ? new FrameTimes(stack) : null;
    }

    /** Has to be {@link #recycle}d before. */
    void begin() {
        used = 0;
        try (var stack = MemoryStack.stackPush()) {
            var info = VkCommandBufferBeginInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkResetCommandBuffer(commands, 0));
            check(vkBeginCommandBuffer(commands, info));
        }
        if (times != null) times.begin(commands);
    }

    void end() {
        if (times != null) times.end(commands);
        check(vkEndCommandBuffer(commands));
    }

    void markSent() {
        isSent = true;
        waitsForImage = false;
    }

    boolean isDone() {
        return !isSent || vkGetFenceStatus(gpu.device, fence) == VK_SUCCESS;
    }

    void await() {
        if (!isDone()) check(vkWaitForFences(gpu.device, fence, true, TIMEOUT_NANOS));
    }

    /** Does what had to wait for this. The GPU has to be done with it. */
    void recycle() {
        if (isSent) {
            if (times != null) times.collect();
            check(vkResetFences(gpu.device, fence));
            isSent = false;
        }
        for (var task : whenDone) task.run();
        whenDone.clear();
    }
}
