package dev.kxnar.bta.pacing;

/**
 * Decides when to begin ticks. Overdue ticks are those that should have begun by now.
 *
 * <p>After a long frame, BTA does all overdue ticks in the next one, which then takes long as well. This begins only one
 * per frame, and none before the last one is done, unless the world falls behind for too long.
 */
public final class TickBacklog {
    private TickBacklog() {}

    /** Like BTA, this forgets any further ticks. */
    private static final int MAX_OVERDUE = 10;

    private static final int MAX_OVERDUE_IF_TOO_SLOW = 3;
    /** If the world has been behind for this long, it was not just one long frame, but the machine is too slow. */
    private static final long TOO_SLOW_AFTER_NANOS = 1_500_000_000;

    private static int overdueTicks;
    private static int newlyDueLastFrame;
    /** When the world was last not behind the clock. */
    private static long onTimeAt;

    private static long heldBackCount;

    /**
     * How many ticks to begin in this frame.
     *
     * @param newlyDue how many ticks have become due since the last frame
     * @param sliced whether {@link TickSlicer} runs them. If not, all begin now, as in BTA
     * @param surroundingsReady whether a tick would find the columns around the player and not have to wait for them
     */
    public static int ticksToBegin(int newlyDue, boolean sliced, boolean surroundingsReady) {
        if (!TickSlicer.enabled() || !sliced) {
            newlyDue += overdueTicks;
            overdueTicks = newlyDueLastFrame = 0;
            onTimeAt = System.nanoTime();
            return Math.min(newlyDue, MAX_OVERDUE);
        }
        overdueTicks = Math.min(overdueTicks + newlyDue, MAX_OVERDUE);
        // At a very low frame rate, several ticks become due in every frame. Then one per frame is not enough.
        int dueInEveryFrame = Math.min(newlyDue, newlyDueLastFrame);
        newlyDueLastFrame = newlyDue;
        if (overdueTicks == 0) {
            onTimeAt = System.nanoTime();
            return 0;
        }
        boolean tooSlow = tooSlow();
        if (mustWait(tooSlow, surroundingsReady)) {
            heldBackCount++;
            return 0;
        }
        int count = Math.max(1, dueInEveryFrame);
        if (tooSlow && overdueTicks > MAX_OVERDUE_IF_TOO_SLOW) count = Math.max(count, catchUp(overdueTicks, newlyDue));
        overdueTicks -= count;
        return count;
    }

    /** Each additional tick forces the previous one to finish without yielding. Repay at most one old tick
     * alongside the newly due ones, even when a long load has left the full ten waiting. */
    static int catchUp(int owed, int newlyDue) {
        return Math.min(owed - MAX_OVERDUE_IF_TOO_SLOW, newlyDue + 1);
    }

    private static boolean mustWait(boolean tooSlow, boolean surroundingsReady) {
        if (TickSlicer.tickUnfinished()) {
            int mostThatCanWait = tooSlow ? MAX_OVERDUE_IF_TOO_SLOW + 1 : MAX_OVERDUE;
            if (TickSlicer.waitingForChunk() || overdueTicks < mostThatCanWait) return true;
        }
        // At the limit a tick has to begin anyway, or else the next ones would be forgotten.
        return !surroundingsReady && overdueTicks < MAX_OVERDUE;
    }

    /** Whether the machine cannot keep up, so that ticks have to take more time from each frame. */
    static boolean tooSlow() {
        return System.nanoTime() - onTimeAt > TOO_SLOW_AFTER_NANOS;
    }

    static int overdueTicks() {
        return overdueTicks;
    }

    public static boolean worldBehindClock() {
        return overdueTicks > 0 || TickSlicer.playerStillToMove();
    }

    static long heldBackCount() {
        return heldBackCount;
    }
}
