package dev.kxnar.bta.pacing;

/**
 * With vsync each refresh of the screen shows the next frame, at even distances in time. The game
 * begins its frames less evenly, so what moves by the clock would shake by that much. This finds the
 * beat that the frames follow, and gives the time that belongs to each.
 */
public final class RefreshBeat {
    /** Follows the frames without copying what is uneven about them. */
    private static final double RATE = 1 / 32., PULL = 1 / 16.;

    private double period, uneven;
    private long last, shown;
    private int steady;

    /** The time to show in a frame that is drawn {@code now}. */
    public long time(long now) {
        long gap = now - last;
        last = now;
        if (gap <= 0 || gap > 100_000_000 || period == 0) {
            period = gap > 0 && gap <= 100_000_000 ? gap : 0;
            uneven = period;
            steady = 0;
            return shown = now;
        }
        // One long frame says little about the others.
        double bound = Math.min(gap, 1.5 * period);
        uneven += (Math.min(Math.abs(gap - period), period) - uneven) * RATE;
        period += (bound - period) * RATE;
        long next = shown + Math.round(period * Math.max(1, Math.rint((now - shown) / period)));
        long off = now - next;
        // Without a beat, or far from it, the clock is right.
        steady = uneven < period / 4 && Math.abs(off) < period ? steady + 1 : 0;
        // Whoever flies must not go back, not even by a hair.
        return shown = Math.max(shown, steady < 16 ? now : next + Math.round(off * PULL));
    }
}
