package btaoptimisations.world;

import static org.junit.jupiter.api.Assertions.assertTrue;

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
            assertTrue(RandomTickBands.inSection(blocks, reacts) == bits);
        }
        assertTrue(RandomTickBands.inSection(null, reacts) == 0);
    }

    @Test
    void knowsWhereTheTicksOfASectionFall() {
        var random = new Random(313);
        for (int section = 0; section < 16; section++) {
            long reachable = RandomTickBands.reachableFrom(section);
            for (int k = 0; k < 20000; k++) {
                int y = random.nextInt() / 4096 & 15 + section * 16;
                assertTrue((reachable & RandomTickBands.bandOf(y)) != 0, () -> "height " + y);
            }
        }
    }
}
