package dev.kxnar.bta.threads;

import dev.kxnar.bta.pacing.TickSlicer;

/**
 * Decides how many workers may run while somebody is playing. Only call it from the game thread, except for
 * {@link #current}.
 *
 * <p>More workers fill the view sooner, but they take caches, memory bandwidth and (in a laptop) power away from the game
 * thread and the graphics processor. So the limit goes up by one while frames are fast, and down when they are slow.
 */
public final class WorkerLimit {
    private static final int MIN_LIMIT =
            Math.min(WorkerPool.SIZE, Math.max(1, Integer.getInteger("btaopt.leastWorkers", 1)));
    /** Enough for a mesh, a column and a save at once on larger machines. Slow frames can still take it down to one. */
    private static final int PARALLEL_JOBS =
            Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() / 4));
    /**
     * Target for the frame budget. Waiting for a separate graphics card, for vsync or for the frame rate limit does
     * not count, because fewer workers would not make that any shorter.
     */
    private static final long SLOW_FRAME_NANOS = Long.getLong("btaopt.frameMicros", 5500) * 1000;

    private static final long FAST_FRAME_NANOS = SLOW_FRAME_NANOS * 3 / 4;
    private static final long AVERAGING_NANOS = 75_000_000;
    /** A longer frame than this means that the game was loading or paused. */
    private static final long INTERRUPTION_NANOS = 1_000_000_000;

    private static final boolean TRACE = Boolean.getBoolean("btaopt.trace");

    private static volatile int limit = WorkerPool.SIZE;

    // Since the limit was last adjusted.
    private static long lastFrame, lastAdjustment, usedAtLastAdjustment, gpuWaitNanos;
    private static int frames;
    private static boolean saturated;

    private static long sumOfLimits, adjustments;

    private WorkerLimit() {}

    static int current() {
        return limit;
    }

    /** To be called once per frame. */
    public static void frameDone() {
        long now = System.nanoTime(), gap = now - lastFrame;
        lastFrame = now;
        frames++;
        if (!saturated) saturated = WorkerPool.allBusy(limit);
        boolean wasInterrupted = gap > INTERRUPTION_NANOS;
        if (!wasInterrupted && now - lastAdjustment < AVERAGING_NANOS) return;
        if (wasInterrupted) set(WorkerPool.SIZE / 2);
        else adjust();
        lastAdjustment = now;
        usedAtLastAdjustment = usedNanos();
        gpuWaitNanos = 0;
        frames = 0;
        saturated = false;
    }

    private static void adjust() {
        long used = usedNanos() - usedAtLastAdjustment, perFrame = (used + gpuWaitNanos) / frames;
        sumOfLimits += limit;
        adjustments++;
        if (TRACE)
            System.out.println("STREAM_CREW limit=" + limit + " frames=" + frames + " used=" + used / frames / 1000
                    + " waited=" + gpuWaitNanos / frames / 1000);
        set(nextLimit(limit, perFrame, saturated, PARALLEL_JOBS));
    }

    static int nextLimit(int current, long perFrame, boolean saturated, int parallelJobs) {
        if (perFrame > 2 * SLOW_FRAME_NANOS) return current / 2;
        // A serial save can otherwise hold up all generation and meshing for seconds. Allow a little more frame
        // time while the last few workers are all occupied, with separate thresholds for adding and removing one.
        if (saturated && current <= parallelJobs) {
            if (perFrame > SLOW_FRAME_NANOS * 3 / 2) return current - 1;
            if (current < parallelJobs && perFrame < SLOW_FRAME_NANOS * 9 / 8) return current + 1;
        } else if (perFrame > SLOW_FRAME_NANOS) return current - 1;
        // Fast frames with idle workers say nothing about how many we can afford after the next teleport.
        if (!saturated && current > parallelJobs) return current - 1;
        if (perFrame < FAST_FRAME_NANOS && (saturated || current < parallelJobs)) return current + 1;
        return current;
    }

    /** What the game thread has needed so far, including the parts of ticks that ran on another thread for it. */
    private static long usedNanos() {
        return ThreadCpuTime.used() + TickSlicer.totalNanos();
    }

    /** Counts time spent waiting for a graphics processor that shares its chip with the workers. */
    public static void waitedForGpu(long nanos) {
        gpuWaitNanos += nanos;
    }

    /** For loading screens, where nobody cares about the frame rate. */
    public static void useAllWorkers() {
        set(WorkerPool.SIZE);
    }

    private static void set(int wanted) {
        int before = limit;
        limit = Math.max(MIN_LIMIT, Math.min(WorkerPool.SIZE, wanted));
        if (limit > before) WorkerPool.wakeReserve();
    }

    public static String stats() {
        return "CREW size=" + WorkerPool.SIZE + " limit=" + limit + " mean="
                + (adjustments == 0 ? WorkerPool.SIZE : sumOfLimits / adjustments);
    }
}
