package dev.kxnar.bta.world;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Parts of a section that random ticks can be skipped in, because nothing there reacts to them. */
class RandomTickBandsTest {
    @Test
    void findsTheQuartersWithBlocksThatReact() {
        var random = new Random(313);
        var reacts = new boolean[16384];
        reacts[144] = true;
        var blocks = new short[4096];
        for (int bits = 0; bits < 16; bits++) {
            Arrays.fill(blocks, (short) 32);
            for (int group = 0; group < 4; group++)
                if ((bits & 1 << group) != 0) blocks[group * 1024 + random.nextInt(1024)] = (short) (144 | 0xc000);
            assertTrue(RandomTickBands.flags(blocks, reacts) == bits);
        }
        assertTrue(RandomTickBands.flags(null, reacts) == 0);
    }

    @Test
    void knowsWhereTheNextTicksOfASectionFall() {
        var random = new Random(313);
        for (int section = 0; section < 16; section++) {
            long reach = RandomTickBands.sectionReach(section);
            int yMask = 15 + (section << 4);
            for (int k = 0; k < 20000; k++) {
                int seed = random.nextInt();
                int step = seed;
                for (int r = 0; r < 3; r++) {
                    step = step * 3 + 1013904223;
                    int y = (step >> 2) / 4096 & yMask;
                    if ((reach & 1L << (y >> 2)) == 0L) fail("sectionReach missed y=" + y + " section=" + section);
                }
                if (RandomTickBands.skip3(seed) != step) fail("skip3 drift");
            }
        }
    }
}
