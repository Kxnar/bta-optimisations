package dev.kxnar.bta.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Columns must be ticked in the order that BTA's hash set has them in, also when the set is not filled again. */
class StableTickAreaTest {
    /** As World does it in each tick. */
    private static void fill(LongOpenHashSet set, int x, int z) {
        set.clear();
        for (int dx = -9; dx <= 9; dx++)
            for (int dz = -9; dz <= 9; dz++) set.add(((long) (x + dx) & 0xffffffffL) | ((long) (z + dz) << 32));
    }

    @Test
    void reusedSetHasTheSameOrder() {
        Random random = new Random(12345);
        StableTickArea area = new StableTickArea();
        LongOpenHashSet original = new LongOpenHashSet(), cached = new LongOpenHashSet();
        int x = 0, z = 0, hits = 0;
        for (int i = 0; i < 5000; i++) {
            if (i % 13 == 0) {
                x = random.nextInt();
                z = random.nextInt();
            }
            if (i % 103 == 0) {
                area.invalidate();
                original.clear();
                cached.clear();
            }
            fill(original, x, z);
            if (!area.reuse(x, z, cached.size())) fill(cached, x, z);
            else hits++;
            assertArrayEquals(original.toLongArray(), cached.toLongArray());
        }
        assertTrue(hits > 4000);
    }
}
