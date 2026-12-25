package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.VK13.*;

import java.util.ArrayList;
import java.util.List;
import org.lwjgl.PointerBuffer;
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

    /**
     * The second one is only used if the game goes on while the {@link SceneRecorder} is still busy with the first, see
     * {@link RenderPasses#leaveFor}. The GPU gets both at once, in this order.
     */
    private final VkCommandBuffer first, second;

    private boolean hasSecondPart;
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
        first = createCommandBuffer(stack);
        second = createCommandBuffer(stack);

        var out = stack.mallocLong(1);
        check(vkCreateFence(gpu.device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, out));
        fence = out.get(0);
        gpu.whenClosed(() -> vkDestroyFence(gpu.device, fence, null));
        imageIsFreeSemaphore = gpu.createSemaphore(stack);
        gpu.whenClosed(() -> vkDestroySemaphore(gpu.device, imageIsFreeSemaphore, null));
        uploads = gpu.memory.createMapped(UPLOAD_BYTES);
        gpu.whenClosed(uploads::free);
        times = PROFILE && gpu.clockMask != 0 ? new FrameTimes(stack) : null;
    }

    /** With a pool of its own, because only one thread at a time may use a pool with all that is in it. */
    private static VkCommandBuffer createCommandBuffer(MemoryStack stack) {
        var out = stack.mallocLong(1);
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
        return new VkCommandBuffer(buffer.get(0), gpu.device);
    }

    /** Where to record what comes next. */
    VkCommandBuffer commands() {
        return hasSecondPart ? second : first;
    }

    boolean hasSecondPart() {
        return hasSecondPart;
    }

    /** Everything from now on goes into the second command buffer. Whoever records the first has to end it. */
    void beginSecondPart() {
        begin(second);
        hasSecondPart = true;
    }

    PointerBuffer parts(MemoryStack stack) {
        return hasSecondPart ? stack.pointers(first, second) : stack.pointers(first);
    }

    /** Has to be {@link #recycle}d before. */
    void begin() {
        used = 0;
        hasSecondPart = false;
        begin(first);
        if (times != null) times.begin(first);
    }

    private static void begin(VkCommandBuffer commands) {
        try (var stack = MemoryStack.stackPush()) {
            var info = VkCommandBufferBeginInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkResetCommandBuffer(commands, 0));
            check(vkBeginCommandBuffer(commands, info));
        }
    }

    void end() {
        if (times != null) times.end(commands());
        check(vkEndCommandBuffer(commands()));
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
