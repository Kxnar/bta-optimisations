package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static dev.kxnar.bta.vulkan.VulkanRenderer.recorder;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.threads.WorkerLimit;
import java.nio.ByteBuffer;
import java.util.function.Supplier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkSubmitInfo;

/**
 * Sends commands to the GPU. The game always records one {@link Submission}, and the GPU works on the ones before.
 *
 * <p>A frame is one submission, or several if it has a lot of data. Whatever a submission uses has to stay as it is until
 * the GPU is done with that, so there is {@link #whenDone}.
 */
final class Submissions {
    /** The one that is being recorded, and the most that the GPU can be behind by. */
    static final int COUNT = 4;

    // For maxUnfinished, in nanoseconds.
    private static final int LONG_FRAME = 3_000_000, SHORT_FRAME = 2_250_000, LONGEST_COUNTED_FRAME = 50_000_000;

    private final Submission[] all = new Submission[COUNT];
    /** Of the {@link #current} one. All before it have been sent off. */
    private long number = -1;

    /** Null if everything happens on the game thread. */
    FrameSubmitter submitter;

    private long lastBegin, averageNanos;

    void open() {
        try (var stack = MemoryStack.stackPush()) {
            for (int i = 0; i < COUNT; i++) all[i] = new Submission(stack);
        }
        if (FrameSubmitter.ACTIVE) {
            submitter = new FrameSubmitter();
            gpu.whenClosed(submitter::close);
        }
        beginNext();
    }

    void close() {
        send(0);
        vkDeviceWaitIdle(gpu.device);
        for (var submission : all) submission.recycle();
    }

    // ---- The current one.

    boolean isOpen() {
        return number >= 0;
    }

    /** Every submission has another number. What lies in {@link #uploads} is lost when it changes. */
    long number() {
        return number;
    }

    /** At least 0 and less than {@link #COUNT}. The GPU is done with whatever had the same index before. */
    int index() {
        return (int) (number % COUNT);
    }

    Submission current() {
        return all[index()];
    }

    VkCommandBuffer commands() {
        return current().commands();
    }

    /** Runs a task when the GPU is done with everything that has been recorded until now. */
    void whenDone(Runnable task) {
        current().whenDone.add(task);
    }

    // ---- Data for the GPU.

    GpuBuffer uploads() {
        return current().uploads;
    }

    /** What {@link #reserve} has given away can be written here. */
    ByteBuffer data() {
        return current().uploads.mapped;
    }

    /**
     * Gives away a part of the current submission's buffer. If it is full, this begins a new submission.
     *
     * @param alignment what the result has to be a multiple of. A power of two.
     */
    int reserve(int bytes, int alignment) {
        if (Audit.ON && TickSlicer.onTickThread()) throw new AssertionError("drawing from a tick");
        ensure(bytes + alignment);
        var submission = current();
        // Rounds up to a multiple of the alignment. For 16, -alignment has all bits set but the lowest four:
        // 33 + 15 = 48 stays 48, and 32 + 15 = 47 becomes 32.
        int start = (submission.used + alignment - 1) & -alignment;
        if (bytes < 0 || bytes > submission.uploads.length - start) {
            throw new IllegalStateException("cannot upload " + bytes + " bytes at once");
        }
        submission.used = start + bytes;
        return start;
    }

    /** Begins a new submission now if this much would not fit into the current one. */
    void ensure(int bytes) {
        if (current().used + bytes > uploads().length) next();
    }

    // ---- From one to the next.

    /** Sends off what has been recorded so far, and goes on with a new submission. */
    void next() {
        send(0);
        beginNext();
    }

    /** The same, but returns only when the GPU has done everything. */
    void finish() {
        send(0);
        check(vkQueueWaitIdle(gpu.queue));
        beginNext();
    }

    /**
     * Sends off everything recorded so far. The caller has to {@link #beginNext}.
     *
     * @param whenDrawn a VkSemaphore for the end of it, or 0
     */
    void send(long whenDrawn) {
        var submission = endCurrent();
        submit(submission, submission.waitsForImage, whenDrawn);
        submission.markSent();
    }

    /** The same on another thread, which then does something else. */
    void sendOnOtherThread(long whenDrawn, Supplier<Integer> afterwards) {
        var submission = endCurrent();
        boolean waitsForImage = submission.waitsForImage;
        submitter.start(() -> {
            submit(submission, waitsForImage, whenDrawn);
            return afterwards.get();
        });
        submission.markSent();
    }

    private Submission endCurrent() {
        VulkanWindow.swapchain.collectPresent();
        LateBackground.finish();
        RenderPasses.end();
        TextureCopies.recordAll();
        BufferCopies.finish();
        recorder.finishAll();
        current().end();
        return current();
    }

    private static void submit(Submission submission, boolean waitsForImage, long whenDrawn) {
        try (var stack = MemoryStack.stackPush()) {
            var info = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(submission.parts(stack));
            if (waitsForImage) {
                int stages = VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
                info.pWaitSemaphores(stack.longs(submission.imageIsFreeSemaphore))
                        .waitSemaphoreCount(1)
                        .pWaitDstStageMask(stack.ints(stages));
            }
            if (whenDrawn != 0) info.pSignalSemaphores(stack.longs(whenDrawn));
            check(vkQueueSubmit(gpu.queue, info, submission.fence));
        }
    }

    void beginNext() {
        number++;
        int limit = maxUnfinished();
        if (limit < COUNT && number >= limit) await(all[(int) ((number - limit) % COUNT)]);
        await(current());
        current().recycle();
        current().begin();
    }

    /**
     * How many submissions may be on their way, this one included. With more of them the GPU stays busy while the game is
     * in a tick, but a picture appears later. So only as many as are done within some nine milliseconds.
     */
    private int maxUnfinished() {
        long now = System.nanoTime();
        // A sixteenth of the difference, so that a single long frame hardly changes the average.
        averageNanos += (Math.min(now - lastBegin, LONGEST_COUNTED_FRAME) - averageNanos) / 16;
        lastBegin = now;
        if (VulkanWindow.vsync || averageNanos > LONG_FRAME) return 2;
        return averageNanos > SHORT_FRAME ? 3 : 4;
    }

    private static void await(Submission submission) {
        if (submission.isDone()) return;
        long start = System.nanoTime();
        submission.await();
        // Integrated graphics shares its power with the workers. With vsync this also waits for the screen.
        if (!gpu.isDiscrete && !VulkanWindow.vsync) WorkerLimit.waitedForGpu(System.nanoTime() - start);
    }
}
