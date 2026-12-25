package dev.kxnar.bta.world;

/** One conservative bit for each four consecutive 16 by 16 planes. */
public interface RandomTickBands {
    long btaopt$bands();

    void btaopt$include(long bits);

    void btaopt$seed(long bits);

    void btaopt$resetBands();

    static int flags(short[] blocks, boolean[] ticks) {
        if (blocks == null) return 0;
        if (blocks.length != 4096) return 15;
        int mask = 0;
        for (int group = 0; group < 4; ++group) {
            for (int i = group << 10, end = i + 1024; i < end; ++i) {
                if (ticks[blocks[i] & BlockCells.ID_MASK]) {
                    mask |= 1 << group;
                    break;
                }
            }
        }
        return mask;
    }

    /** 64-bit mask of every 4-layer band whose y can be reached by (val / 4096) & (15 + s * 16). */
    static long sectionReach(int section) {
        int yMask = 15 + (section << 4);
        long bits = 0;
        for (int b = 0; b < 64; b++) if (((b << 2) & ~yMask) == 0) bits |= 1L << b;
        return bits;
    }

    /** Exact three steps of World.updateLCG = updateLCG * 3 + 1013904223. */
    static int skip3(int lcg) {
        return lcg * 27 + (1013904223 * 13);
    }
}
