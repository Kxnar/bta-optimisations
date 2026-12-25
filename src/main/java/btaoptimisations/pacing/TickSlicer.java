package btaoptimisations.pacing;

import btaoptimisations.world.ChunkStreamer;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.util.debug.Debug;

/**
 * Cuts ticks into slices and draws frames in between, so that no frame has to wait for a whole tick.
 *
 * <p>Java cannot pause a method in the middle and go on with it later, except by pausing its thread. So ticks have their own
 * thread. It never runs at the same time as the game thread, the two take turns: the game thread hands over the turn in
 * {@link #runSlice} and sleeps. The tick calls {@link #yieldPoint} again and again, which gives the turn back once the time
 * for this slice is up. {@code TickPausesMixin} puts these calls into BTA's code.
 *
 * <p>For everybody else, both threads are "the game thread". Use {@link #logicalThread} instead of
 * {@link Thread#currentThread} to compare.
 *
 * <p>{@link TickBacklog} decides when ticks begin, and {@link LateTickView} what frames show while a tick is half done.
 */
public final class TickSlicer {
    private TickSlicer() {}

    /** Mixed into entities, so that they know which tick last moved them. */
    public interface TickStamped {
        int btaopt$lastTick();

        void btaopt$lastTick(int tick);
    }

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.slices");

    // ---- How long a slice may take, in nanoseconds.

    /** A tick should be done after this part of the time until the next one. */
    private static final double TARGET_PROGRESS = Double.parseDouble(System.getProperty("btaopt.slices.done", "0.85"));
    /** Handing over the turn takes time as well, so a shorter slice is not worth it. */
    private static final long MIN_SLICE_NANOS = 150_000;
    // If half of a frame is longer than one of the next two, that is the limit. Otherwise a tick would need more slices
    // than there are frames at a low frame rate.
    private static final long MAX_FIRST_SLICE_NANOS = 2_000_000;
    private static final long MAX_SLICE_NANOS = 2_500_000;
    /** For the last frame before the next tick is due. */
    private static final long LAST_SLICE_NANOS = 3_000_000;

    /** If there are overdue ticks. */
    private static final long OVERDUE_SLICE_NANOS = 2_500_000;

    private static final long EXTRA_PER_OVERDUE_TICK_NANOS = 500_000;
    private static final long MAX_OVERDUE_SLICE_NANOS = 4_000_000;
    /** If the machine is too slow to keep up otherwise. */
    private static final long CATCH_UP_SLICE_NANOS = 6_000_000;

    /** Not Long.MAX_VALUE, because that would overflow when the current time is added. */
    private static final long NO_LIMIT = Long.MAX_VALUE / 2;

    // A frame or tick that takes longer counts as this much in the averages, so that a single one does not spoil them.
    private static final long LONG_FRAME_NANOS = 16_000_000;
    private static final long LONG_TICK_NANOS = 20_000_000;
    /** Shorter ones count as this much. */
    private static final long SHORTEST_FRAME_NANOS = 500_000;

    // ---- The two threads.

    private static final int GAME_THREAD = 0, TICK_THREAD = 1;
    private static Thread gameThread, tickThread;
    /**
     * Whose turn it is. Only the thread that has the turn may use the fields below. They do not have to be volatile, because
     * everything that a thread did before it wrote to this one is visible to the thread that reads it.
     */
    private static volatile int turn;

    /** The tick that has begun but is not done yet, or null. */
    private static Runnable currentTick;
    /** Something that the tick wants the game thread to do for it. */
    private static Runnable gameThreadTask;
    /** What the tick or {@link #gameThreadTask} has thrown. */
    private static Throwable tickFailure, taskFailure;

    /** When the tick has to give the turn back. */
    private static long sliceEnd;

    private static boolean isSliceRunning;
    private static boolean isFirstSlice;
    /** Whether this slice goes on until the tick is done. */
    private static boolean isFinishing;

    private static boolean isWaitingForChunk;

    private static int tickNumber;
    private static long tickStart;
    /** The tick may not give its turn back before this player has moved. Null if there is no player. */
    private static Object tickingPlayer;

    private static boolean playerMoved;
    /** Which parts of the tick are not done yet. */
    static boolean entitiesPending, blockEntitiesPending, clockPending, particlesPending;
    /** {@link ChunkStreamer#neverWait} as the tick left it. */
    private static boolean tickNeverWaits;

    // ---- What the length of a slice depends on.

    /** The time from one tick to the next, not how long the work takes. */
    private static long tickLength = 50_000_000;

    private static long lastFrame, averageFrameNanos = LONG_FRAME_NANOS;
    private static long spentThisTick, expectedTickNanos;

    // ---- For the statistics.

    private static long tickCount, sliceCount, longestSlice, chunkWaits;
    /** Nanoseconds in all slices, and in the first ones of each tick. */
    private static long totalNanos, firstSlicesNanos;

    public static boolean enabled() {
        return !OFF;
    }

    /** The current thread, or the game thread if this is the thread of ticks. */
    public static Thread logicalThread() {
        var current = Thread.currentThread();
        return current == tickThread ? gameThread : current;
    }

    /** Whether this is the thread of ticks, which cannot use the window or OpenGL. See {@link #runOnGameThread}. */
    public static boolean onTickThread() {
        return tickThread != null && Thread.currentThread() == tickThread;
    }

    // ---- The game thread.

    /** Begins a tick. Its first slice goes on at least until this player has moved. */
    public static void begin(Runnable tickBody, Object player) {
        finish();
        if (tickThread == null) startTickThread();
        LateTickView.tickBegins(player);
        tickNumber++;
        tickCount++;
        tickStart = System.nanoTime();
        currentTick = tickBody;
        tickNeverWaits = false;
        tickingPlayer = player;
        playerMoved = player == null;
        entitiesPending = blockEntitiesPending = clockPending = particlesPending = true;
        spentThisTick = 0;
        isFirstSlice = true;
        long budget = sliceBudget(0);
        if (!LoadingScreenHold.isHeld())
            budget = Math.min(budget, Math.max(MAX_FIRST_SLICE_NANOS, averageFrameNanos / 2));
        runSlice(budget);
    }

    private static void startTickThread() {
        gameThread = Thread.currentThread();
        tickThread = new Thread(null, TickSlicer::tickThreadLoop, "BTA tick", 16 << 20, false);
        tickThread.setDaemon(true);
        tickThread.start();
    }

    /** Goes on with the tick. To be called once between two frames. */
    public static void slice(float partialTicks, float ticksPerSecond) {
        long now = System.nanoTime();
        averageFrameNanos += (Math.min(now - lastFrame, LONG_FRAME_NANOS) - averageFrameNanos) / 8;
        lastFrame = now;
        tickLength = (long) (1e9 / ticksPerSecond);
        if (currentTick != null && !isFirstSlice) runSlice(sliceBudget(partialTicks));
        isFirstSlice = false;
    }

    /** How long the next slice may take. {@code progress} is how much of the time until the next tick has passed. */
    private static long sliceBudget(float progress) {
        int overdue = TickBacklog.overdueTicks();
        if (overdue > 0) {
            if (LoadingScreenHold.isHeld()) return LAST_SLICE_NANOS * (1 + overdue);
            if (TickBacklog.tooSlow()) return Math.min(CATCH_UP_SLICE_NANOS, LAST_SLICE_NANOS * (1 + overdue));
            return Math.max(
                    Math.min(MAX_OVERDUE_SLICE_NANOS, OVERDUE_SLICE_NANOS + EXTRA_PER_OVERDUE_TICK_NANOS * overdue),
                    Math.min(CATCH_UP_SLICE_NANOS, averageFrameNanos / 2));
        }
        double framesLeft =
                (TARGET_PROGRESS - progress) * tickLength / Math.max(averageFrameNanos, SHORTEST_FRAME_NANOS);
        if (framesLeft <= 1) return LAST_SLICE_NANOS;
        // If this tick has more to do than the last ones, there may seem to be nothing left. Do not believe that.
        long workLeft = Math.max(expectedTickNanos - spentThisTick, expectedTickNanos / 4);
        long share = (long) (workLeft / framesLeft);
        return Math.min(Math.max(MAX_SLICE_NANOS, averageFrameNanos / 2), Math.max(MIN_SLICE_NANOS, share));
    }

    /** Runs whatever is left of the last tick. */
    public static void finish() {
        if (currentTick != null && !isSliceRunning) runSlice(NO_LIMIT);
    }

    public static boolean tickUnfinished() {
        return currentTick != null;
    }

    static boolean playerStillToMove() {
        return currentTick != null && !playerMoved;
    }

    static boolean waitingForChunk() {
        return isWaitingForChunk;
    }

    static long tickLength() {
        return tickLength;
    }

    /** Between two frames: when the unfinished tick began, or now if there is none. */
    public static long idleSince() {
        return currentTick != null ? tickStart : System.nanoTime();
    }

    /** Lets the tick run, and does what it asks for in {@link #runOnGameThread} meanwhile. */
    private static void runSlice(long budget) {
        long start = System.nanoTime();
        sliceEnd = start + budget;
        isFinishing = budget == NO_LIMIT;
        isSliceRunning = true;
        // A frame may do without columns that are missing, but a tick may not.
        boolean frameNeverWaits = ChunkStreamer.neverWait;
        ChunkStreamer.neverWait = tickNeverWaits;
        Debug.push("slice");
        var frameProfile = Debug.currentProfiler;
        enterTickProfile(frameProfile);
        try {
            while (true) {
                turn = TICK_THREAD;
                LockSupport.unpark(tickThread);
                awaitTurn(GAME_THREAD);
                var task = gameThreadTask;
                if (task == null) break;
                gameThreadTask = null;
                try {
                    task.run();
                } catch (Throwable thrown) {
                    taskFailure = thrown;
                }
            }
        } finally {
            isSliceRunning = false;
            tickNeverWaits = ChunkStreamer.neverWait;
            ChunkStreamer.neverWait = frameNeverWaits;
            leaveTickProfile(frameProfile);
            Debug.pop();
        }
        long took = System.nanoTime() - start;
        spentThisTick += took;
        totalNanos += took;
        if (isFirstSlice) firstSlicesNanos += took;
        sliceCount++;
        longestSlice = Math.max(longestSlice, took);
        if (currentTick == null) tickEnded();
    }

    private static void tickEnded() {
        entitiesPending = blockEntitiesPending = clockPending = particlesPending = false;
        tickingPlayer = null;
        long spent = Math.min(spentThisTick, LONG_TICK_NANOS);
        // An average that goes up faster than down.
        expectedTickNanos += (spent - expectedTickNanos) / (spent > expectedTickNanos ? 4 : 8);
        var thrown = tickFailure;
        tickFailure = null;
        if (thrown != null) TickSlicer.<RuntimeException>rethrow(thrown);
    }

    // ---- BTA's profiler has a stack of what is being measured, and each frame starts with a new one. The tick has its
    // own part of it, which is put on top of the stack of the frame for each slice and taken off after it.

    /** The top of the part that belongs to the tick, and what is below that part. Null between ticks. */
    private static Debug.Profiler tickProfile, tickProfileBase;

    private static void enterTickProfile(Debug.Profiler frameProfile) {
        if (tickProfile == null) tickProfileBase = tickProfile = frameProfile;
        long now = System.nanoTime();
        for (var part = tickProfile; part != null && part != tickProfileBase; part = part.parent) part.startTime = now;
        Debug.currentProfiler = tickProfile;
    }

    private static void leaveTickProfile(Debug.Profiler frameProfile) {
        long now = System.nanoTime();
        tickProfile = Debug.currentProfiler;
        for (var part = tickProfile; part != null && part != tickProfileBase; part = part.parent) {
            part.time += now - part.startTime;
            part.startTime = now;
        }
        Debug.currentProfiler = frameProfile;
        if (currentTick == null) tickProfile = null;
    }

    /** Throws any exception, even a checked one. The compiler takes T for a RuntimeException, and Java never checks. */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void rethrow(Throwable thrown) throws T {
        throw (T) thrown;
    }

    // ---- The tick.

    private static void tickThreadLoop() {
        while (true) {
            awaitTurn(TICK_THREAD);
            try {
                currentTick.run();
            } catch (Throwable thrown) {
                tickFailure = thrown;
            }
            currentTick = null;
            giveTurnBack();
        }
    }

    private static void giveTurnBack() {
        turn = GAME_THREAD;
        LockSupport.unpark(gameThread);
    }

    private static void awaitTurn(int thread) {
        while (turn != thread) LockSupport.park(TickSlicer.class);
    }

    /**
     * A tick may stop here and let frames be drawn. It must not hold a lock now, or anything from a pool that belongs to the
     * game thread. Does nothing on other threads.
     */
    public static void yieldPoint() {
        if (System.nanoTime() < sliceEnd || Thread.currentThread() != tickThread) return;
        if (!playerMoved) {
            if (entitiesPending && ((TickStamped) tickingPlayer).btaopt$lastTick() != tickNumber) return;
            playerMoved = true;
        }
        giveTurnBack();
        awaitTurn(TICK_THREAD);
    }

    /** Whether this is a tick that may call {@link #waitOneFrame}. */
    public static boolean mayWaitAcrossFrames() {
        return onTickThread() && !isFinishing;
    }

    /**
     * Lets the game draw a frame because the tick needs a column that is not finished. This can happen anywhere in a tick,
     * even in the middle of a collision check. So the frame must not use the list that World keeps for those.
     */
    public static void waitOneFrame() {
        isWaitingForChunk = true;
        chunkWaits++;
        giveTurnBack();
        awaitTurn(TICK_THREAD);
        isWaitingForChunk = false;
    }

    /** Has the game thread do something that needs the window or OpenGL, and waits for it. Only call it in a tick. */
    public static void runOnGameThread(Runnable task) {
        gameThreadTask = task;
        giveTurnBack();
        awaitTurn(TICK_THREAD);
        var thrown = taskFailure;
        taskFailure = null;
        if (thrown != null) TickSlicer.<RuntimeException>rethrow(thrown);
    }

    /** For {@link TickStamped}. */
    public static int tickNumber() {
        return tickNumber;
    }

    // BTA's code calls these when a part of the tick is done. If slices are off, that is on the game thread.

    public static void entitiesDone() {
        if (onTickThread()) entitiesPending = false;
    }

    public static void blockEntitiesDone() {
        if (onTickThread()) blockEntitiesPending = false;
    }

    public static void clockDone() {
        if (onTickThread()) clockPending = false;
    }

    // ---- Statistics.

    /** Nanoseconds in all slices so far. */
    public static long totalNanos() {
        return totalNanos;
    }

    public static String stats() {
        return "SLICES ticks=" + tickCount + " pieces=" + sliceCount + " first_us="
                + firstSlicesNanos / 1000 / Math.max(tickCount, 1) + " expected_us=" + expectedTickNanos / 1000
                + " longest_us=" + longestSlice / 1000 + " held=" + TickBacklog.heldBackCount() + " starved="
                + chunkWaits;
    }
}
