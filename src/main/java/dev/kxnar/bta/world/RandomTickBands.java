package dev.kxnar.bta.world;

/**
 * Where in a column random ticks can do anything. BTA draws random cells all over a column and looks
 * whether the block there reacts, such as grass or leaves. Most columns have such blocks at only a few heights.
 *
 * <p>So a column is divided into 64 bands, each four blocks high, and a long has a bit for each. A bit may be
 * set without need, but never missing. {@link ChunkHooks#btaopt$tickBands} keeps them.
 */
public final class RandomTickBands {
    private RandomTickBands() {}

    /** For a column that nobody has looked through. */
    public static final long UNKNOWN = -1L;

    public static long bandOf(int y) {
        return 1L << (y >> 2);
    }

    /** The four bits of one section. */
    public static int inSection(short[] blocks, boolean[] reacts) {
        if (blocks == null) return 0;
        int bands = 0;
        for (int band = 0; band < 4; band++) {
            for (int i = band << 10, end = i + 1024; i < end; i++) {
                if (reacts[blocks[i] & BlockCells.ID_MASK]) {
                    bands |= 1 << band;
                    break;
                }
            }
        }
        return bands;
    }

    /**
     * The bands that the random ticks of a section can fall into. These are not only its own: BTA applies
     * {@code 15 + section * 16} to the random height as a bit mask, so the lower sections get more ticks.
     */
    public static long reachableFrom(int section) {
        int mask = 15 + section * 16;
        long bands = 0;
        for (int y = 0; y < 256; y += 4) if ((y & ~mask) == 0) bands |= bandOf(y);
        return bands;
    }
}
