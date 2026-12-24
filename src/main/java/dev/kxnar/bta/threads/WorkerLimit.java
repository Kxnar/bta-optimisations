package dev.kxnar.bta.threads;

import dev.kxnar.bta.pacing.TickSlicer;

/**
 * How many workers may run while somebody is playing.
 *
 * More of them fill the view sooner, but they share their caches, memory and, in a laptop, one power
 * budget with the game thread and the graphics processor. All of these run slower then, and the frames
 * with them. So the limit goes up by one while frames are short, and down when they are not.
 */
public final class WorkerLimit {
    private static final int LEAST =
            Math.min(WorkerPool.SIZE, Math.max(1, Integer.getInteger("btaopt.leastWorkers", 1)));
    /**
     * The limit goes down when frames take more work than this. That includes waiting for a processor,
     * and for graphics that share their power and memory with the workers. It leaves out a graphics
     * card, vsync and a frame limit, which fewer workers would not shorten.
     */
    private static final long SLOW_FRAME_NANOS = Long.getLong("btaopt.frameMicros", 5500) * 1000;
    /** The limit goes up when they take less than this. */
    private static final long FAST_FRAME_NANOS = SLOW_FRAME_NANOS * 3 / 4;
    /** Frames are averaged over this time. */
    private static final long WINDOW_NANOS = 75_000_000;
    /** After a gap like this the game was loading or paused. */
    private static final long INTERRUPTION_NANOS = 1_000_000_000;

    private static final boolean TRACE = Boolean.getBoolean("btaopt.trace");

    private static volatile int limit = WorkerPool.SIZE;

    // The current window.
    private static long lastFrame, windowStart, usedAtWindowStart, gpuWaitNanos;
    private static int frames;

    // For the statistics.
    private static long limitSum, windows;

    private WorkerLimit() {}

    static int current() {
        return limit;
    }

    /** The game thread is about to show a frame. */
    public static void frameDone() {
        long now = System.nanoTime(), gap = now - lastFrame;
        lastFrame = now;
        frames++;
        if (gap > INTERRUPTION_NANOS) set(WorkerPool.SIZE / 2);
        else if (now - windowStart < WINDOW_NANOS) return;
        else adjust();
        windowStart = now;
        usedAtWindowStart = usedNanos();
        gpuWaitNanos = 0;
        frames = 0;
    }

    private static void adjust() {
        long used = usedNanos() - usedAtWindowStart, perFrame = (used + gpuWaitNanos) / frames;
        limitSum += limit;
        windows++;
        if (TRACE)
            System.out.println("STREAM_CREW limit=" + limit + " frames=" + frames + " used=" + used / frames / 1000
                    + " waited=" + gpuWaitNanos / frames / 1000);
        if (perFrame > 2 * SLOW_FRAME_NANOS) set(limit / 2);
        else if (perFrame > SLOW_FRAME_NANOS) set(limit - 1);
        else if (perFrame < FAST_FRAME_NANOS) set(limit + 1);
    }

    /** Work of the game thread, including parts of ticks. The game thread stands still while those run. */
    private static long usedNanos() {
        return ThreadCpuTime.used() + TickSlicer.totalNanos();
    }

    /** The game thread has waited this long for graphics on the same chip. */
    public static void waitedForGpu(long nanos) {
        gpuWaitNanos += nanos;
    }

    /** Nobody sees frames now, so everybody works. */
    public static void useAllWorkers() {
        set(WorkerPool.SIZE);
    }

    private static void set(int wanted) {
        int before = limit;
        limit = Math.max(LEAST, Math.min(WorkerPool.SIZE, wanted));
        if (limit > before) WorkerPool.wakeReserve();
    }

    public static String stats() {
        return "CREW size=" + WorkerPool.SIZE + " limit=" + limit + " mean="
                + (windows == 0 ? WorkerPool.SIZE : limitSum / windows);
    }
}
