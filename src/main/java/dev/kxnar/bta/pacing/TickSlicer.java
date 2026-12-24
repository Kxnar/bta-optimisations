package dev.kxnar.bta.pacing;

import dev.kxnar.bta.world.ChunkStreamer;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.util.debug.Debug;

/**
 * Cuts the long part of a tick into slices with frames in between, so that no frame waits for a whole tick.
 *
 * A tick runs on a thread of its own, but never at the same time as the game thread. The two take turns:
 * the game thread hands over its turn in {@link #runSlice} and sleeps, and the tick gives it back at the next
 * {@link #yieldPoint} once its time is up. To the rest of the game, both are the game thread, see
 * {@link #logicalThread}. BTA's code calls {@link #yieldPoint} from the places listed in TickPausesMixin.
 *
 * {@link TickBacklog} decides when ticks begin, and {@link LateTickView} what to show of the world while one
 * is under way.
 */
public final class TickSlicer {
    private TickSlicer() {}

    /** An entity knows which tick last moved it. */
    public interface TickStamped {
        int btaopt$lastTick();

        void btaopt$lastTick(int tick);
    }

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.slices");

    // ---- How long a slice may take, in nanoseconds.

    /** How far into its 50 ms a tick should be done. */
    private static final double TARGET_PROGRESS = Double.parseDouble(System.getProperty("btaopt.slices.done", "0.85"));
    /** Less than this is not worth waking the other thread for. */
    private static final long MIN_SLICE_NANOS = 150_000;
    /**
     * The first slice takes at least this, and later ones no more than the next line says, or than half of
     * a frame if frames are long. With a fixed limit a long tick would not end before the next one is due
     * when there are few frames.
     */
    private static final long FIRST_SLICE_NANOS = 2_000_000;

    private static final long MAX_SLICE_NANOS = 2_500_000;
    /** For the last frame before the next tick is due. */
    private static final long LAST_SLICE_NANOS = 3_000_000;

    /** While another tick waits for this one, with a bit more for each that does. */
    private static final long OVERDUE_SLICE_NANOS = 2_500_000;

    private static final long EXTRA_PER_OVERDUE_TICK_NANOS = 500_000;
    private static final long MAX_OVERDUE_SLICE_NANOS = 4_000_000;
    /** The limit if ticks cannot keep up otherwise. */
    private static final long CATCH_UP_SLICE_NANOS = 6_000_000;

    /** Until the tick is done. Still far from an overflow when the current time is added. */
    private static final long NO_LIMIT = Long.MAX_VALUE / 2;

    /** Frames that take longer than this say nothing about the usual ones. */
    private static final long LONG_FRAME_NANOS = 16_000_000;
    /** Ticks that take longer than this say nothing about the usual ones. */
    private static final long LONG_TICK_NANOS = 20_000_000;

    // ---- The two threads.

    private static final int GAME_THREAD = 0, TICK_THREAD = 1;
    private static Thread gameThread, tickThread;
    /** Whose turn it is. Writing it publishes everything below, which belongs to whoever has the turn. */
    private static volatile int turn;

    /** The tick that is under way, or null. */
    private static Runnable currentTick;
    /** Something that the tick wants the game thread to do for it. */
    private static Runnable gameThreadTask;
    /** What the tick, or a task it asked for, has thrown. */
    private static Throwable tickFailure, taskFailure;

    /** When the tick has to give the turn back. */
    private static long sliceEnd;

    private static boolean sliceRunning;
    /** The tick has begun in this frame. */
    private static boolean firstSlice;
    /** This slice goes on until the tick is done. */
    private static boolean finishing;
    /** The tick gave its turn back because a column it needs is missing. */
    private static boolean waitingForChunk;

    private static int tickNumber;
    private static long tickStart;
    /** The player who must have moved before the tick may stop for the first time, or null. */
    private static Object tickingPlayer;

    private static boolean playerMoved;
    /** Parts of the tick that are not done yet. */
    static boolean entitiesPending, blockEntitiesPending, clockPending, particlesPending;
    /** {@link ChunkStreamer#neverWait} as the tick left it. */
    private static boolean tickNeverWaits;

    // ---- Measured, for the budget.

    /** How long a tick lasts by the clock. */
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

    /** The current thread, or the game thread if that has lent its turn to this one. */
    public static Thread logicalThread() {
        var current = Thread.currentThread();
        return current == tickThread ? gameThread : current;
    }

    /** Whether this is a tick on its own thread. It cannot use the window or OpenGL. */
    public static boolean onTickThread() {
        return tickThread != null && Thread.currentThread() == tickThread;
    }

    // ---- The game thread.

    /** Begins the rest of a tick. The first slice goes on at least until this player has moved. */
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
        firstSlice = true;
        long budget = sliceBudget(0);
        if (!LoadingScreenHold.isHeld()) budget = Math.min(budget, Math.max(FIRST_SLICE_NANOS, averageFrameNanos / 2));
        runSlice(budget);
    }

    private static void startTickThread() {
        gameThread = Thread.currentThread();
        tickThread = new Thread(null, TickSlicer::tickThreadLoop, "BTA tick", 16 << 20, false);
        tickThread.setDaemon(true);
        tickThread.start();
    }

    /** Between two frames: goes on with the tick. */
    public static void slice(float partialTicks, float ticksPerSecond) {
        long now = System.nanoTime();
        averageFrameNanos += (Math.min(now - lastFrame, LONG_FRAME_NANOS) - averageFrameNanos) / 8;
        lastFrame = now;
        tickLength = (long) (1e9 / ticksPerSecond);
        if (currentTick != null && !firstSlice) runSlice(sliceBudget(partialTicks));
        firstSlice = false;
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
        double framesLeft = (TARGET_PROGRESS - progress) * tickLength / Math.max(averageFrameNanos, 500_000);
        if (framesLeft <= 1) return LAST_SLICE_NANOS;
        // More to do than last time: do not leave it all to the end.
        long workLeft = Math.max(expectedTickNanos - spentThisTick, expectedTickNanos / 4);
        return Math.min(Math.max(MAX_SLICE_NANOS, averageFrameNanos / 2), Math.max(MIN_SLICE_NANOS, (long)
                (workLeft / framesLeft)));
    }

    /** Runs whatever is left of the last tick. */
    public static void finish() {
        if (currentTick != null && !sliceRunning) runSlice(NO_LIMIT);
    }

    /** Whether the last tick has not ended yet. */
    public static boolean tickUnfinished() {
        return currentTick != null;
    }

    /** Whether the tick under way has yet to move the player. */
    static boolean playerStillToMove() {
        return currentTick != null && !playerMoved;
    }

    static boolean waitingForChunk() {
        return waitingForChunk;
    }

    static long tickLength() {
        return tickLength;
    }

    /** Between two frames: every part of a tick that has not ended began after this time. */
    public static long idleSince() {
        return currentTick != null ? tickStart : System.nanoTime();
    }

    /** Hands the turn to the tick, and does what it asks for, until it gives the turn back for good. */
    private static void runSlice(long budget) {
        long start = System.nanoTime();
        sliceEnd = start + budget;
        finishing = budget == NO_LIMIT;
        sliceRunning = true;
        // What the frame does without must not be missing in a tick.
        boolean frameNeverWaits = ChunkStreamer.neverWait;
        ChunkStreamer.neverWait = tickNeverWaits;
        Debug.push("slice");
        var frameProfile = Debug.currentProfiler;
        enterTickProfile(frameProfile);
        try {
            for (; ; ) {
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
            sliceRunning = false;
            tickNeverWaits = ChunkStreamer.neverWait;
            ChunkStreamer.neverWait = frameNeverWaits;
            leaveTickProfile(frameProfile);
            Debug.pop();
        }
        long took = System.nanoTime() - start;
        spentThisTick += took;
        totalNanos += took;
        if (firstSlice) firstSlicesNanos += took;
        sliceCount++;
        longestSlice = Math.max(longestSlice, took);
        if (currentTick == null) tickEnded();
    }

    private static void tickEnded() {
        entitiesPending = blockEntitiesPending = clockPending = particlesPending = false;
        tickingPlayer = null;
        long spent = Math.min(spentThisTick, LONG_TICK_NANOS);
        // Adapts faster to more work than to less.
        expectedTickNanos += (spent - expectedTickNanos) / (spent > expectedTickNanos ? 4 : 8);
        var thrown = tickFailure;
        tickFailure = null;
        if (thrown != null) TickSlicer.<RuntimeException>rethrow(thrown);
    }

    // ---- BTA's profiler has one stack, which each frame starts afresh. A tick that has stopped keeps its part of
    // the stack, with all clocks in it standing still.

    /** Where the tick is in its part of the stack, and what that part stands on. Null between ticks. */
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

    /** Throws a checked exception as well, as the game would have without slices. */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void rethrow(Throwable thrown) throws T {
        throw (T) thrown;
    }

    // ---- The tick.

    private static void tickThreadLoop() {
        for (; ; ) {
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

    /** A tick may stop here. Nothing it holds may come from a pool, and no lock. */
    public static void yieldPoint() {
        if (System.nanoTime() < sliceEnd || Thread.currentThread() != tickThread) return;
        if (!playerMoved) {
            if (entitiesPending && ((TickStamped) tickingPlayer).btaopt$lastTick() != tickNumber) return;
            playerMoved = true;
        }
        giveTurnBack();
        awaitTurn(TICK_THREAD);
    }

    /** Whether a tick may let frames pass while it waits for something that other threads prepare. */
    public static boolean mayWaitAcrossFrames() {
        return onTickThread() && !finishing;
    }

    /**
     * Lets the game draw a frame in the middle of a tick, which cannot go on before a column is
     * finished. Unlike {@link #yieldPoint} this may be anywhere in it, so the game thread must not use
     * what World keeps for collisions.
     */
    public static void waitOneFrame() {
        waitingForChunk = true;
        chunkWaits++;
        giveTurnBack();
        awaitTurn(TICK_THREAD);
        waitingForChunk = false;
    }

    /** Has the game thread do something that a tick must not do itself, and waits for it. */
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

    // What the tick has got to. Without slices these are called on the game thread, and nothing is ever pending.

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
