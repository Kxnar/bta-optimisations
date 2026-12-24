package dev.kxnar.bta.worldgen;

import java.util.Random;

/**
 * java.util.Random for one thread. The same numbers, without the atomic
 * exchange that every single draw costs there.
 */
public final class SingleThreadRandom extends Random {
    private static final long MULTIPLIER = 0x5deece66dL, MASK = (1L << 48) - 1;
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
        state = state * MULTIPLIER + 0xb & MASK;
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

    private static final long MULTIPLIER2 = MULTIPLIER * MULTIPLIER, ADD2 = 0xb * (MULTIPLIER + 1);
    private static final long MULTIPLIER4 = MULTIPLIER2 * MULTIPLIER2, ADD4 = ADD2 * (MULTIPLIER2 + 1);
    /** Every bit of a state that a number drawn again does not have to have set. */
    private static final long LOOSE = ~(0x3fffffffL << 18);

    /** Like {@code count} calls of nextInt(3). Four independent streams, since each draw waits for the one before. */
    public void skip(int count) {
        long last = state,
                a = last * MULTIPLIER + 0xb,
                b = last * MULTIPLIER2 + ADD2,
                c = b * MULTIPLIER + 0xb,
                d = last * MULTIPLIER4 + ADD4;
        for (; count >= 4; count -= 4) {
            if ((a | LOOSE) == -1 || (b | LOOSE) == -1 || (c | LOOSE) == -1 || (d | LOOSE) == -1) break;
            last = d;
            a = a * MULTIPLIER4 + ADD4;
            b = b * MULTIPLIER4 + ADD4;
            c = c * MULTIPLIER4 + ADD4;
            d = d * MULTIPLIER4 + ADD4;
        }
        state = last & MASK;
        for (; count > 0; count--) draw();
    }
}
