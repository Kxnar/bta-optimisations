package btaoptimisations.world;

/**
 * Remembers at which heights of a column random ticks can do anything. BTA picks random blocks all over a column and looks
 * whether they react to it, as grass and leaves do. Most columns have such blocks at only a few heights.
 *
 * <p>A column is 256 blocks high, and a long has 64 bits. So each bit stands for a band that is four blocks high: bit 0 for
 * the heights 0 to 3, bit 1 for 4 to 7, and so on. A bit that is 0 promises that nothing there reacts. A bit that is 1
 * promises nothing. {@link ChunkHooks#btaopt$tickBands} keeps the bits of each column.
 */
public final class RandomTickBands {
    private RandomTickBands() {}

    private static final int CELLS_PER_BAND = 4 * 16 * 16;

    /** All 64 bits are 1: any block of this column may react. */
    public static final long UNKNOWN = -1L;

    public static long bandOf(int y) {
        return 1L << (y >> 2);
    }

    /** The four bits of one section, which is 16 blocks high. The lowest bit is for its lowest four layers. */
    public static int inSection(short[] blocks, boolean[] reacts) {
        if (blocks == null) return 0;
        int bands = 0;
        for (int band = 0; band < 4; band++) {
            for (int i = band * CELLS_PER_BAND, end = i + CELLS_PER_BAND; i < end; i++) {
                if (reacts[blocks[i] & BlockCells.ID_MASK]) {
                    bands |= 1 << band;
                    break;
                }
            }
        }
        return bands;
    }

    /**
     * The bands that the random ticks of a section can fall into, which are not only its own.
     *
     * <p>BTA picks the height as {@code random & (15 + section * 16)}, as if that gave a number up to the top of the
     * section. But {@code &} keeps only those bits that are 1 in the mask. For section 2 the mask is 47 = 0b10_1111, so
     * it gives 0 to 15 or 32 to 47, and never 16 to 31. We need exactly the same ticks, so we do the same.
     */
    public static long reachableFrom(int section) {
        int mask = 15 + section * 16;
        long bands = 0;
        for (int y = 0; y < 256; y += 4) {
            boolean canBePicked = (y & ~mask) == 0; // no bit outside of the mask
            if (canBePicked) bands |= bandOf(y);
        }
        return bands;
    }
}
