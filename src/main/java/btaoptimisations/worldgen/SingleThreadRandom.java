package btaoptimisations.worldgen;

import java.util.Random;

/**
 * Draws the same numbers as {@link Random}, but only one thread may use it. Random pays for being safe with several threads
 * on every draw.
 *
 * <p>Random is a linear congruential generator. It has a state of 48 bits, and each draw does
 * {@code state = (state * MULTIPLIER + ADD) % 2^48} and returns the upper bits of that. The three constants are part of its
 * documentation.
 */
public final class SingleThreadRandom extends Random {
    private static final long MULTIPLIER = 0x5deece66dL, ADD = 11, MASK = (1L << 48) - 1;
    private long state;

    public SingleThreadRandom(long seed) {
        super(seed);
    }

    // The constructor of Random calls this, too.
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

    // The slow part of a draw is the remainder in bits % 3. For most heights the result does not depend on it, so the
    // next two methods only compute it if it does.

    /** The same as {@code y >= from - nextInt(3)}. */
    public boolean reaches(int y, int from) {
        int bits = draw();
        return y >= from || y >= from - 2 && y >= from - bits % 3;
    }

    /** The same as {@code y <= to - nextInt(3)}. */
    public boolean within(int y, int to) {
        int bits = draw();
        return y <= to - 2 || y <= to && y <= to - bits % 3;
    }

    /**
     * The 31 bits that nextInt(3) divides by 3. There are 2^31 possible values, which 3 does not divide evenly, so 0 and 1
     * would come up a tiny bit more often than 2. That is why Random draws again if it gets one of the last two values.
     */
    private int draw() {
        int bits;
        do bits = next(31);
        while (bits >= 0x7ffffffe);
        return bits;
    }

    // One step with these goes as far as two or four steps with MULTIPLIER and ADD. Two draws are
    //   (state * M + A) * M + A  =  state * (M * M) + A * (M + 1),
    // which has the same form as a single one. In a small example with M = 3 and A = 1, two draws from 5 are
    // 5 * 3 + 1 = 16 and 16 * 3 + 1 = 49, and one step gives 5 * 9 + 4 = 49 at once.
    private static final long MULTIPLIER2 = MULTIPLIER * MULTIPLIER, ADD2 = ADD * (MULTIPLIER + 1);
    private static final long MULTIPLIER4 = MULTIPLIER2 * MULTIPLIER2, ADD4 = ADD2 * (MULTIPLIER2 + 1);
    /**
     * A draw uses the upper 31 of the 48 bits, and these are the upper 29 of those. For a bound of up to 5, Random only
     * rejects some of the last four values, which end in 00, 01, 10 or 11 and have a 1 in all other 29 places.
     */
    private static final long HIGHEST_BITS = 0x1fffffffL << 19;

    /**
     * Does the same as {@code count} calls of nextInt(bound). The bound may be 5 at most.
     *
     * <p>If Random never rejected a draw, this could jump to the end in a single step. As it is, somebody has to look at
     * every fucking one of them. But at least the processor can do four at a time here, because {@code a}, {@code b},
     * {@code c} and {@code d} (the next four states) do not depend on each other.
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
        // The upper 16 bits were allowed to overflow until here. They never change the lower 48.
        state = before & MASK;
        for (; count > 0; count--) nextInt(bound);
    }

    private static boolean mayBeRejected(long state) {
        return (state & HIGHEST_BITS) == HIGHEST_BITS;
    }
}
