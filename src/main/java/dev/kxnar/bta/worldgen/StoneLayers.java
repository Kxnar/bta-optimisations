package dev.kxnar.bta.worldgen;

/**
 * Which stone BTA puts at which height of a block column: basalt at the bottom, then permafrost in cold biomes, then
 * granite and limestone. The borders are ragged, because for each border that BTA compares a block with, it moves the
 * border down by a random number from 0 to 2.
 *
 * <p>These random numbers come from the same sequence as everything else in the chunk. So {@link #pick} has to draw exactly
 * as many as BTA does, in the same order, even where they change nothing.
 *
 * @param basalt whether there is basalt in this block column, and so on for the others
 * @param basaltShift how far the layer is moved up from its usual height, and so on for the others
 */
public record StoneLayers(
        Ids ids,
        int minY,
        int maxY,
        boolean basalt,
        boolean granite,
        boolean limestone,
        int basaltShift,
        int graniteShift,
        int limestoneShift) {
    /** The block ids of the four stones. */
    public record Ids(int basalt, int permafrost, int granite, int limestone) {}

    /** The block stays what it is. */
    public static final int KEEP = -1;

    // The usual heights, counted from the bottom of the world. Basalt begins at 0.
    private static final int BASALT_HEIGHT = 30;
    private static final int PERMAFROST_FROM = 56;
    /** In a tundra. In a glacier permafrost has no upper border. */
    private static final int PERMAFROST_TO = 92;
    /** Also for limestone. */
    private static final int GRANITE_FROM = 64, GRANITE_HEIGHT = 64;

    /** The block id for this height, or {@link #KEEP}. The conditions and draws are in BTA's order. */
    public int pick(boolean glacier, boolean tundra, int y, SingleThreadRandom random) {
        return pick(
                ids.basalt,
                ids.permafrost,
                ids.granite,
                ids.limestone,
                minY,
                maxY,
                basalt,
                granite,
                limestone,
                basaltShift,
                graniteShift,
                limestoneShift,
                glacier,
                tundra,
                y,
                random);
    }

    /** Allocation-free primitive overload of {@link #pick(boolean, boolean, int, SingleThreadRandom)}. */
    static int pick(
            int basaltId,
            int permafrostId,
            int graniteId,
            int limestoneId,
            int minY,
            int maxY,
            boolean basalt,
            boolean granite,
            boolean limestone,
            int basaltShift,
            int graniteShift,
            int limestoneShift,
            boolean glacier,
            boolean tundra,
            int y,
            SingleThreadRandom random) {
        int basaltFrom = minY + basaltShift;
        if (random.reaches(y, basaltFrom) && random.within(y, basaltFrom + BASALT_HEIGHT) && basalt) return basaltId;
        int permafrostFrom = minY + PERMAFROST_FROM + graniteShift / 4;
        if (glacier && random.reaches(y, permafrostFrom) && y <= maxY) return permafrostId;
        if (tundra && random.reaches(y, permafrostFrom) && random.within(y, minY + PERMAFROST_TO + graniteShift / 8))
            return permafrostId;
        int graniteFrom = minY + GRANITE_FROM + graniteShift;
        if (random.reaches(y, graniteFrom) && random.within(y, graniteFrom + GRANITE_HEIGHT) && granite)
            return graniteId;
        int limestoneFrom = minY + GRANITE_FROM + limestoneShift;
        if (random.reaches(y, limestoneFrom) && random.within(y, limestoneFrom + GRANITE_HEIGHT) && limestone)
            return limestoneId;
        return KEEP;
    }

    // ---- Away from the borders the random numbers do not matter. There the answer is the same for many blocks, and
    // all that remains is to skip the numbers that BTA would have drawn.

    /** What {@link #predict} returns near a ragged border. */
    static final long DEPENDS_ON_RANDOM_NUMBERS = 0;

    /**
     * What {@link #pick} returns for this height and also for those below it, down to {@link #lowest}. This is pick with
     * the same conditions in the same order, but it counts the random numbers instead of drawing them.
     *
     * <p>Read the answer with {@link #lowest}, {@link #stone} and {@link #draws}, unless it is
     * {@link #DEPENDS_ON_RANDOM_NUMBERS}.
     */
    public long predict(boolean glacier, boolean tundra, int y) {
        return predict(
                ids.basalt,
                ids.permafrost,
                ids.granite,
                ids.limestone,
                minY,
                basalt,
                granite,
                limestone,
                basaltShift,
                graniteShift,
                limestoneShift,
                glacier,
                tundra,
                y);
    }

    /** Allocation-free primitive overload of {@link #predict(boolean, boolean, int)}. */
    static long predict(
            int basaltId,
            int permafrostId,
            int graniteId,
            int limestoneId,
            int minY,
            boolean basalt,
            boolean granite,
            boolean limestone,
            int basaltShift,
            int graniteShift,
            int limestoneShift,
            boolean glacier,
            boolean tundra,
            int y) {
        int lowest = minY, draws = 1;
        int from = minY + basaltShift, to = from + BASALT_HEIGHT;
        if (y >= from - 2) {
            if (isRagged(y, from, to)) return DEPENDS_ON_RANDOM_NUMBERS;
            draws++;
            lowest = from;
            if (y > to) lowest = to + 1;
            else if (basalt) return prediction(lowest, basaltId, draws);
        }
        if (glacier || tundra) {
            from = minY + PERMAFROST_FROM + graniteShift / 4;
            to = minY + PERMAFROST_TO + graniteShift / 8;
            draws++;
            if (y >= from - 2) {
                if (y < from) return DEPENDS_ON_RANDOM_NUMBERS;
                lowest = Math.max(lowest, from);
                if (glacier) return prediction(lowest, permafrostId, draws);
                if (isRagged(y, from, to)) return DEPENDS_ON_RANDOM_NUMBERS;
                draws++;
                if (y <= to) return prediction(lowest, permafrostId, draws);
                lowest = Math.max(lowest, to + 1);
            }
        }
        from = minY + GRANITE_FROM + graniteShift;
        to = from + GRANITE_HEIGHT;
        draws++;
        if (y >= from - 2) {
            if (isRagged(y, from, to)) return DEPENDS_ON_RANDOM_NUMBERS;
            draws++;
            lowest = Math.max(lowest, from);
            if (y > to) lowest = Math.max(lowest, to + 1);
            else if (granite) return prediction(lowest, graniteId, draws);
        }
        from = minY + GRANITE_FROM + limestoneShift;
        to = from + GRANITE_HEIGHT;
        draws++;
        if (y >= from - 2) {
            if (isRagged(y, from, to)) return DEPENDS_ON_RANDOM_NUMBERS;
            draws++;
            lowest = Math.max(lowest, from);
            if (y > to) lowest = Math.max(lowest, to + 1);
            else if (limestone) return prediction(lowest, limestoneId, draws);
        }
        return prediction(lowest, 0, draws);
    }

    /**
     * Whether a random number decides if this height is in the layer. A border can move down by up to 2, so that is the case
     * just below {@code from} and just below {@code to}. Only for heights of at least {@code from - 2}.
     */
    private static boolean isRagged(int y, int from, int to) {
        return y < from || y > to - 2 && y <= to;
    }

    /**
     * Three numbers in one long, so that nothing has to be allocated for each block: the height in the upper 32 bits, the
     * number of draws in the lowest 4, and the stone in between. There are always 1 to 8 draws, so this is never
     * {@link #DEPENDS_ON_RANDOM_NUMBERS}.
     */
    private static long prediction(int lowest, int stone, int draws) {
        return (long) lowest << 32 | stone << 4 | draws;
    }

    /** The lowest height that the prediction is right for. */
    public static int lowest(long prediction) {
        return (int) (prediction >> 32);
    }

    /** The block id, or 0 for {@link #KEEP}. */
    public static int stone(long prediction) {
        return (int) prediction >> 4;
    }

    /** How many random numbers BTA draws for each block. */
    public static int draws(long prediction) {
        return (int) prediction & 15;
    }
}
