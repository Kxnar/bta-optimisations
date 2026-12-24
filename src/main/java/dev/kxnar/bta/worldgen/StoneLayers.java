package dev.kxnar.bta.worldgen;

/**
 * Which stone BTA puts at which height below one block column: basalt at the bottom, then permafrost in cold
 * biomes, then granite and limestone. The borders are ragged, because BTA draws a random number from 0 to 2 for
 * each border that it compares a block with.
 *
 * The random numbers come from the same sequence as everything else in the chunk. So {@link #pick} has to draw
 * exactly as many as BTA does, in the same order, even where they change nothing.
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

    // The usual heights, counted from the bottom of the world. Basalt begins right there.
    private static final int BASALT_HEIGHT = 30;
    private static final int PERMAFROST_FROM = 56;
    /** In a tundra. In a glacier permafrost has no upper border. */
    private static final int PERMAFROST_TO = 92;
    /** The same for limestone. */
    private static final int GRANITE_FROM = 64, GRANITE_HEIGHT = 64;

    /** The block id for this height, or {@link #KEEP}. The conditions and draws are in BTA's order. */
    public int pick(boolean glacier, boolean tundra, int y, SingleThreadRandom random) {
        int basaltFrom = minY + basaltShift;
        if (random.reaches(y, basaltFrom) && random.within(y, basaltFrom + BASALT_HEIGHT) && basalt) return ids.basalt;
        int permafrostFrom = minY + PERMAFROST_FROM + graniteShift / 4;
        if (glacier && random.reaches(y, permafrostFrom) && y <= maxY) return ids.permafrost;
        if (tundra && random.reaches(y, permafrostFrom) && random.within(y, minY + PERMAFROST_TO + graniteShift / 8))
            return ids.permafrost;
        int graniteFrom = minY + GRANITE_FROM + graniteShift;
        if (random.reaches(y, graniteFrom) && random.within(y, graniteFrom + GRANITE_HEIGHT) && granite)
            return ids.granite;
        int limestoneFrom = minY + GRANITE_FROM + limestoneShift;
        if (random.reaches(y, limestoneFrom) && random.within(y, limestoneFrom + GRANITE_HEIGHT) && limestone)
            return ids.limestone;
        return KEEP;
    }

    // ---- Away from the borders the random numbers change nothing. There the answer is the same for a whole run
    // of blocks, and all that is left to do is to skip the numbers that BTA would have drawn.

    /**
     * What {@link #pick} returns at this height and those below it, or 0 if that depends on random numbers.
     * Read the answer with {@link #lowest}, {@link #stone} and {@link #draws}.
     */
    public long predict(boolean glacier, boolean tundra, int y) {
        int lowest = minY, draws = 1;
        int from = minY + basaltShift, to = from + BASALT_HEIGHT;
        if (y >= from - 2) {
            if (isRagged(y, from, to)) return 0;
            draws++;
            lowest = from;
            if (y > to) lowest = to + 1;
            else if (basalt) return prediction(lowest, ids.basalt, draws);
        }
        if (glacier || tundra) {
            from = minY + PERMAFROST_FROM + graniteShift / 4;
            to = minY + PERMAFROST_TO + graniteShift / 8;
            draws++;
            if (y >= from - 2) {
                if (y < from) return 0;
                lowest = Math.max(lowest, from);
                if (glacier) return prediction(lowest, ids.permafrost, draws);
                if (isRagged(y, from, to)) return 0;
                draws++;
                if (y <= to) return prediction(lowest, ids.permafrost, draws);
                lowest = Math.max(lowest, to + 1);
            }
        }
        for (int layer = 0; layer < 2; layer++) {
            boolean isGranite = layer == 0;
            from = minY + GRANITE_FROM + (isGranite ? graniteShift : limestoneShift);
            to = from + GRANITE_HEIGHT;
            draws++;
            if (y < from - 2) continue;
            if (isRagged(y, from, to)) return 0;
            draws++;
            lowest = Math.max(lowest, from);
            if (y > to) lowest = Math.max(lowest, to + 1);
            else if (isGranite ? granite : limestone)
                return prediction(lowest, isGranite ? ids.granite : ids.limestone, draws);
        }
        return prediction(lowest, 0, draws);
    }

    /** Whether a random number decides at this height, which is known to be at least {@code from - 2}. */
    private static boolean isRagged(int y, int from, int to) {
        return y < from || y > to - 2 && y <= to;
    }

    private static long prediction(int lowest, int stone, int draws) {
        return (long) lowest << 32 | stone << 4 | draws;
    }

    /** The lowest height that the prediction holds for. */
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
