package dev.kxnar.bta.pacing;

/**
 * Ticks whose time has come, but which have not begun.
 *
 * After a long frame the original does all the ticks that it missed in the next one, which then takes long as
 * well. This begins one per frame, and none before the last one is done, unless the world stays behind.
 */
public final class TickBacklog {
    private TickBacklog() {}

    /** The original does no more than ten at once either, and drops the rest. */
    private static final int MOST = 10;
    /** On a machine that is too slow, no more than this many are left for later. */
    private static final int MOST_IF_TOO_SLOW = 3;
    /** After this long it is not one long frame that the world has to make up for: the machine is too slow. */
    private static final long TOO_SLOW_AFTER_NANOS = 1_500_000_000;

    private static int overdueTicks;
    /** New ones in the last frame. */
    private static int dueLastFrame;
    /** When nothing was overdue last. */
    private static long onTimeAt;

    private static long heldBackCount;

    /**
     * How many ticks to begin in this frame.
     *
     * @param newlyDue ticks whose time has come since the last frame
     * @param sliced whether {@link TickSlicer} runs them. Without that all begin now, as in the original
     * @param surroundingsReady whether a tick would find the columns around the player. Without them none begins
     */
    public static int ticksToBegin(int newlyDue, boolean sliced, boolean surroundingsReady) {
        if (!TickSlicer.enabled() || !sliced) {
            newlyDue += overdueTicks;
            overdueTicks = dueLastFrame = 0;
            return Math.min(newlyDue, MOST);
        }
        overdueTicks = Math.min(overdueTicks + newlyDue, MOST);
        // If there are several in every frame then there have to be.
        int usual = Math.min(newlyDue, dueLastFrame);
        dueLastFrame = newlyDue;
        if (overdueTicks == 0) {
            onTimeAt = System.nanoTime();
            return 0;
        }
        boolean tooSlow = tooSlow();
        if (mustWait(tooSlow, surroundingsReady)) {
            heldBackCount++;
            return 0;
        }
        int count = Math.max(Math.max(1, usual), tooSlow ? overdueTicks - MOST_IF_TOO_SLOW : 0);
        overdueTicks -= count;
        return count;
    }

    private static boolean mustWait(boolean tooSlow, boolean surroundingsReady) {
        // The clock drops what is overdue beyond ten, so by then a tick begins in any case and waits for what it needs.
        if (TickSlicer.tickUnfinished()
                && (TickSlicer.waitingForChunk() || overdueTicks < (tooSlow ? MOST_IF_TOO_SLOW + 1 : MOST)))
            return true;
        return !surroundingsReady && overdueTicks < MOST;
    }

    /** Whether the world has been behind the clock for so long that it needs more time than frames would like. */
    static boolean tooSlow() {
        return System.nanoTime() - onTimeAt > TOO_SLOW_AFTER_NANOS;
    }

    static int overdueTicks() {
        return overdueTicks;
    }

    /** Whether the world is behind the clock. Nothing moves on until it has caught up. */
    public static boolean worldBehindClock() {
        return overdueTicks > 0 || TickSlicer.playerStillToMove();
    }

    static long heldBackCount() {
        return heldBackCount;
    }
}
