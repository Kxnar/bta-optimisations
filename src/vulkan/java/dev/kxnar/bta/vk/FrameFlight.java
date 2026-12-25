package dev.kxnar.bta.vk;

import static dev.kxnar.bta.vk.Device.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK13.*;

import java.util.concurrent.locks.LockSupport;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Exclusive ownership of one sealed frame, from the end of recording to
 * vkQueuePresentKHR returning. No game objects or host pointers are borrowed.
 * The next window update must collect the receipt. No extra frame in flight.
 */
public final class FrameFlight {
    static final boolean ACTIVE = Swapchain.DIRECT
            && !Boolean.getBoolean("btaopt.disable.frameFlight")
            && !Boolean.getBoolean("btaopt.earlyPresent");
    private static final boolean ALWAYS = Boolean.getBoolean("btaopt.alwaysFrameFlight");

    // A short idle update provides little overlap. Avoid a worker wake
    // immediately followed by a wait unless a tick or lighting pass is due.
    public static boolean useful(net.minecraft.client.Minecraft mc) {
        if (!ACTIVE || ALWAYS) return true;
        // Without long ticks the next frame is begun at once, and would only wait for the worker.
        if (dev.kxnar.bta.Slices.on() && !mc.isMultiplayerWorld()) return false;
        return mc.timer.partialTicks >= 0.94f
                || mc.currentWorld.getLightingEngine().pendingUpdates() > 0;
    }

    private final Thread owner = Thread.currentThread();
    private final Thread worker;
    private final VkQueue queue;
    private VkCommandBuffer compute, graphics;
    private long acquired, finished, fence, chain;
    private int index;
    private volatile int state;
    private volatile boolean stopping;
    private Throwable failure;
    private long submit, present, returned;
    private int result;
    private long delivered, ready;

    FrameFlight(VkQueue queue) {
        this.queue = queue;
        worker = new Thread(null, this::run, "BTA Vulkan submission", 0, false);
        worker.setDaemon(true);
        worker.start();
    }

    void offer(Slot slot, boolean wait, long signal, long swapchain, int image) {
        if (state != 0 || stopping || Thread.currentThread() != owner)
            throw new IllegalStateException("frame already leased");
        compute = slot.grouped ? slot.visibility : null;
        graphics = slot.cmd;
        acquired = wait ? slot.acquire : 0;
        finished = signal;
        fence = slot.fence;
        chain = swapchain;
        index = image;
        state = 1;
        LockSupport.unpark(worker);
    }

    private void run() {
        while (!stopping) {
            if (state != 1) {
                LockSupport.park(this);
                Thread.interrupted();
                continue;
            }
            try (var s = MemoryStack.stackPush()) {
                long t = PROFILE ? System.nanoTime() : 0;
                Device.submit(s, queue, graphics, compute, acquired, finished, fence);
                var info = VkPresentInfoKHR.calloc(s)
                        .sType$Default()
                        .pWaitSemaphores(s.longs(finished))
                        .swapchainCount(1)
                        .pSwapchains(s.longs(chain))
                        .pImageIndices(s.ints(index));
                long start = PROFILE ? System.nanoTime() : 0;
                result = vkQueuePresentKHR(queue, info);
                if (PROFILE) {
                    returned = System.nanoTime();
                    submit = start - t;
                    present = returned - start;
                }
            } catch (Throwable error) {
                failure = error;
            }
            synchronized (this) {
                state = 2;
                notifyAll();
            }
        }
    }

    boolean pending() {
        return state != 0;
    }

    int collect() {
        if (Thread.currentThread() != owner || state == 0) throw new IllegalStateException("invalid frame owner");
        if (state == 2) ready++;
        boolean interrupted = false;
        if (state != 2)
            synchronized (this) {
                while (state != 2)
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
            }
        if (interrupted) Thread.currentThread().interrupt();
        state = 0;
        if (failure != null) throw new IllegalStateException("Vulkan queue failed", failure);
        if (PROFILE) {
            gpu.submitNs += submit;
            gpu.presentNs += present;
            if (result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR) FrameStats.presented(returned);
            FrameStats.finish();
        }
        delivered++;
        return result;
    }

    void close() {
        stopping = true;
        LockSupport.unpark(worker);
        boolean interrupted = false;
        while (worker.isAlive())
            try {
                worker.join();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        if (interrupted) Thread.currentThread().interrupt();
        System.out.println("FRAME_FLIGHT delivered=" + delivered + " ready=" + ready);
    }
}
