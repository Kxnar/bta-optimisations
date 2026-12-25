package btaoptimisations.worldgen;

/**
 * Starting values for java.util.Random from which one of the next draws is rejected.
 *
 * {@code nextInt(3)} and {@code nextInt(5)} draw again if they get one of the few highest numbers, because
 * these would make the small results a little more likely. That happens about once in two billion draws, so
 * ordinary tests never see it.
 */
final class RejectedDraws {
    private RejectedDraws() {}

    private static final long MASK = (1L << 48) - 1, MULTIPLIER = 0x5deece66dL, INVERSE = 0xdfe05bcb1365L;

    /** One of the next nine draws from each of these is rejected. */
    static long[] seeds() {
        long[] seeds = new long[4 * 9 * 50];
        int count = 0;
        for (int highest = 0x7ffffffc; highest >= 0; highest++)
            for (int ahead = 1; ahead <= 9; ahead++)
                for (int low = 0; low < 50; low++) {
                    long state = ((long) highest << 17 | low * 2621L) & MASK;
                    for (int i = 0; i < ahead; i++) state = stateBefore(state);
                    seeds[count++] = state ^ MULTIPLIER;
                }
        return seeds;
    }

    private static long stateBefore(long state) {
        return (state - 11) * INVERSE & MASK;
    }
}
