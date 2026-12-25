package btaoptimisations.pacing;

/**
 * Smooths the clock for vsync. The screen shows frames at even intervals, but the game begins them less evenly. If things
 * moved by the real clock, they would visibly shake by that difference.
 *
 * <p>So this measures the interval at which frames follow each other, and gives each frame a time that is one interval after
 * the last one. In addition it always moves a little towards the real clock, so that the two never drift apart. This is
 * called a phase-locked loop: https://en.wikipedia.org/wiki/Phase-locked_loop
 */
public final class RefreshBeat {
    /** How much of what a new frame says goes into the averages. */
    private static final double AVERAGING = 1 / 32.;
    /** How much of the difference to the real clock is corrected in each frame. */
    private static final double CORRECTION = 1 / 16.;
    /** After a longer gap than this the game was loading or paused. */
    private static final long MAX_GAP_NANOS = 100_000_000;
    /** So many frames in a row have to be regular before this trusts the beat more than the clock. */
    private static final int REGULAR_FRAMES_NEEDED = 16;

    /** The average time from one frame to the next, and by how much single frames differ from that. 0 if unknown. */
    private double period, deviation;
    /** The real time of the last frame, and the time that was returned for it. */
    private long lastNow, lastResult;

    private int regularFrames;

    /** The time to show in a frame that is drawn {@code now}. Never less than the last one. */
    public long time(long now) {
        long gap = now - lastNow;
        lastNow = now;
        boolean isUsableGap = gap > 0 && gap <= MAX_GAP_NANOS;
        if (!isUsableGap || period == 0) {
            period = isUsableGap ? gap : 0;
            deviation = period;
            regularFrames = 0;
            return lastResult = now;
        }
        // The limits keep a single long frame from spoiling the averages.
        deviation += (Math.min(Math.abs(gap - period), period) - deviation) * AVERAGING;
        period += (Math.min(gap, 1.5 * period) - period) * AVERAGING;

        double refreshes = Math.max(1, Math.rint((now - lastResult) / period)); // more than 1 if a frame was too late
        long next = lastResult + Math.round(period * refreshes);
        long error = now - next;
        boolean isRegular = deviation < period / 4 && Math.abs(error) < period;
        regularFrames = isRegular ? regularFrames + 1 : 0;
        long result = regularFrames < REGULAR_FRAMES_NEEDED ? now : next + Math.round(error * CORRECTION);
        return lastResult = Math.max(lastResult, result);
    }
}
