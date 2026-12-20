package dev.kxnar.bta;

/** One conservative bit for each four consecutive 16 by 16 planes. */
public interface TickBands {
    long btaopt$bands();
    void btaopt$include(long bits);

    static int flags(short[] blocks, boolean[] ticks) {
        if (blocks == null) return 0;
        if (blocks.length != 4096) return 15;
        int mask = 0;
        for (int group = 0; group < 4; ++group) {
            for (int i = group << 10, end = i+1024; i < end; ++i) {
                if (ticks[blocks[i] & 0x3fff]) {
                    mask |= 1 << group;
                    break;
                }
            }
        }
        return mask;
    }
}
