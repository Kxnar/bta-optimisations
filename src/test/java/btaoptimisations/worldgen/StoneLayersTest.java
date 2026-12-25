package btaoptimisations.worldgen;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Which kind of stone is where, against BTA's conditions and with the same random draws. */
class StoneLayersTest {
    /** Runs of blocks that need no look at each one, and single blocks for the rest. */
    @Test
    void predictsAndPicksLikeBta() {
        var random = new Random(77);
        var ids = new StoneLayers.Ids(1, 2, 3, 4);
        int predicted = 0, all = 0;
        for (int round = 0; round < 20000; round++) {
            boolean glacier = round % 5 == 0, tundra = round % 5 == 1;
            int minY = random.nextInt(3) * 16;
            var layers = new StoneLayers(
                    ids,
                    minY,
                    minY + (random.nextBoolean() ? 127 : 200),
                    random.nextBoolean(),
                    random.nextBoolean(),
                    random.nextBoolean(),
                    random.nextInt(25) - 12,
                    random.nextInt(25) - 12,
                    random.nextInt(25) - 12);
            long seed = random.nextLong();
            var original = new Random(seed);
            var fast = new SingleThreadRandom(seed);
            for (int y = layers.maxY(); y >= minY; ) {
                all++;
                long prediction = layers.predict(glacier, tundra, y);
                if (prediction == 0) {
                    assertTrue(originalStone(layers, glacier, tundra, y, original)
                            == layers.pick(glacier, tundra, y, fast));
                    y--;
                    continue;
                }
                int lowest = Math.max(minY, StoneLayers.lowest(prediction)), stone = StoneLayers.stone(prediction);
                assertTrue(lowest <= y);
                fast.skip(StoneLayers.draws(prediction) * (y - lowest + 1), 3);
                for (; y >= lowest; y--, predicted++)
                    assertTrue(originalStone(layers, glacier, tundra, y, original)
                            == (stone == 0 ? StoneLayers.KEEP : stone));
            }
            assertTrue(original.nextLong() == fast.nextLong());
        }
        assertTrue(predicted > all);
    }

    /** From SurfaceGeneratorOverworld.generateSurface. */
    private static int originalStone(StoneLayers l, boolean glacier, boolean tundra, int y, Random random) {
        int minY = l.minY(), granite = l.graniteShift(), limestone = l.limestoneShift();
        if (y >= minY + l.basaltShift() - random.nextInt(3)
                && y <= minY + 30 + l.basaltShift() - random.nextInt(3)
                && l.basalt()) return 1;
        if (glacier && y >= minY + 56 + granite / 4 - random.nextInt(3) && y <= l.maxY()) return 2;
        if (tundra
                && y >= minY + 56 + granite / 4 - random.nextInt(3)
                && y <= minY + 92 + granite / 8 - random.nextInt(3)) return 2;
        if (y >= minY + 64 + granite - random.nextInt(3)
                && y <= minY + 128 + granite - random.nextInt(3)
                && l.granite()) return 3;
        if (y >= minY + 64 + limestone - random.nextInt(3)
                && y <= minY + 128 + limestone - random.nextInt(3)
                && l.limestone()) return 4;
        return -1;
    }
}
