package dev.kxnar.bta.worldgen;

import java.util.Random;

/**
 * java.util.Random for a single thread. It draws the same numbers, without what each draw costs there to be safe
 * with several threads.
 */
public final class SingleThreadRandom extends Random {
    private static final long MULTIPLIER = 0x5deece66dL, ADD = 11, MASK = (1L << 48) - 1;
    private long state;

    public SingleThreadRandom(long seed) {
        super(seed);
    }

    // Also called by the constructor of Random.
    @Override
    public void setSeed(long seed) {
        super.setSeed(seed);
        state = (seed ^ MULTIPLIER) & MASK;
    }

    @Override
    protected int next(int bits) {
        state = state * MULTIPLIER + ADD & MASK;
        return (int) (state >>> 48 - bits);
    }

    /** {@code y >= from - nextInt(3)}. Most of the time that does not depend on the number, only on drawing it. */
    public boolean reaches(int y, int from) {
        int bits = draw();
        return y >= from || y >= from - 2 && y >= from - bits % 3;
    }

    /** {@code y <= to - nextInt(3)} */
    public boolean within(int y, int to) {
        int bits = draw();
        return y <= to - 2 || y <= to && y <= to - bits % 3;
    }

    /** The bits that nextInt(3) settles on. */
    private int draw() {
        int bits;
        do bits = next(31);
        while (bits >= 0x7ffffffe);
        return bits;
    }

    // What takes a state two and four draws further in one step.
    private static final long MULTIPLIER2 = MULTIPLIER * MULTIPLIER, ADD2 = ADD * (MULTIPLIER + 1);
    private static final long MULTIPLIER4 = MULTIPLIER2 * MULTIPLIER2, ADD4 = ADD2 * (MULTIPLIER2 + 1);
    /** The highest 29 of the 31 bits that a draw uses. A draw that is rejected has all of them set. */
    private static final long HIGHEST_BITS = 0x1fffffffL << 19;

    /**
     * The same as {@code count} calls of nextInt(bound), for a bound up to 5.
     *
     * <p>One could jump ahead in a single step if Java did not reject a draw every now and then, so each draw
     * has to be looked at. That can still be four at a time, because no draw waits for the one before it.
     */
    public void skip(int count, int bound) {
        long before = state;
        long a = before * MULTIPLIER + ADD, b = before * MULTIPLIER2 + ADD2;
        long c = b * MULTIPLIER + ADD, d = before * MULTIPLIER4 + ADD4;
        for (; count >= 4; count -= 4) {
            if (mayBeRejected(a) || mayBeRejected(b) || mayBeRejected(c) || mayBeRejected(d)) break;
            before = d;
            a = a * MULTIPLIER4 + ADD4;
            b = b * MULTIPLIER4 + ADD4;
            c = c * MULTIPLIER4 + ADD4;
            d = d * MULTIPLIER4 + ADD4;
        }
        state = before & MASK;
        for (; count > 0; count--) nextInt(bound);
    }

    private static boolean mayBeRejected(long state) {
        return (state & HIGHEST_BITS) == HIGHEST_BITS;
    }
}
