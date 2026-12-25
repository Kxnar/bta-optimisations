package btaoptimisations.worldgen;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** In which order columns are loaded. */
class LoadAreaTest {
    @Test
    void straightAheadComesBeforeTheCornerOfASmallerSquare() {
        assertTrue(LoadArea.order(7, 0, 0) < LoadArea.order(6, 6, 0));
    }

    @Test
    void neighboursAreNeverLessUrgentThanTheColumnThatNeedsThem() {
        for (int ring : new int[] {0, ChunkPipeline.DECORATE_RING, ChunkPipeline.TERRAIN_RING})
            for (int x = -36; x <= 36; x++)
                for (int z = -36; z <= 36; z++) {
                    // What a finished column needs is never less urgent than the column.
                    long finished = LoadArea.order(x, z, 0) >>> 32;
                    assertTrue(finished == x * x + z * z);
                    for (int dx = -ring; dx <= ring; dx++)
                        for (int dz = -ring; dz <= ring; dz++)
                            assertTrue(LoadArea.order(x + dx, z + dz, ring) >>> 32 <= finished);
                    assertTrue(LoadArea.order(x, z, ring) >= 0);
                }
    }
}
