package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.need;

import btaoptimisations.pacing.TickSlicer;
import btaoptimisations.threads.HelperThread;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;

/**
 * Hands finished frames to the driver on a second thread. That can take a while, and the game can begin with a tick
 * in the meantime. There is never more than one frame here, and the game collects it before it uses the queue itself.
 */
public final class FrameSubmitter {
    static final boolean ACTIVE = !Boolean.getBoolean("btaopt.disable.frameFlight");
    /** From this part of a tick on, the next one is likely to begin before the next frame. */
    private static final float TICK_IS_NEAR = 0.94f;

    private final ExecutorService thread = HelperThread.create("BTA Vulkan submission");
    private CompletableFuture<Integer> result;

    /** Whether the game has something to do besides the next frame. Otherwise it would only wait for this thread. */
    public static boolean isUseful(Minecraft minecraft) {
        if (!ACTIVE) return false;
        // With slices of ticks between the frames, the next frame begins at once.
        if (TickSlicer.enabled() && !minecraft.isMultiplayerWorld()) return false;
        return minecraft.timer.partialTicks >= TICK_IS_NEAR
                || minecraft.currentWorld.getLightingEngine().pendingUpdates() > 0;
    }

    /** @param work submits a frame and shows it. Returns a VkResult. */
    void start(Supplier<Integer> work) {
        need(result == null, "the last frame has not been collected");
        result = CompletableFuture.supplyAsync(work, thread);
    }

    boolean pending() {
        return result != null;
    }

    /** Waits for the frame if it has to. */
    int collect() {
        int value = result.join();
        result = null;
        return value;
    }

    void close() {
        thread.shutdown();
    }
}
