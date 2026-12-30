package dev.kxnar.bta.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    @Test
    void matchesEveryFieldWithoutAllocating() {
        var area = new LoadArea(true, 3, -4, 2, -3, 12, true, 5, 6);
        assertTrue(area.matches(true, 3, -4, 2, -3, 12, true, 5, 6));
        assertFalse(area.matches(false, 3, -4, 2, -3, 12, true, 5, 6));
        assertFalse(area.matches(true, 4, -4, 2, -3, 12, true, 5, 6));
        assertFalse(area.matches(true, 3, -5, 2, -3, 12, true, 5, 6));
        assertFalse(area.matches(true, 3, -4, 1, -3, 12, true, 5, 6));
        assertFalse(area.matches(true, 3, -4, 2, -2, 12, true, 5, 6));
        assertFalse(area.matches(true, 3, -4, 2, -3, 13, true, 5, 6));
        assertFalse(area.matches(true, 3, -4, 2, -3, 12, false, 5, 6));
        assertFalse(area.matches(true, 3, -4, 2, -3, 12, true, 6, 6));
        assertFalse(area.matches(true, 3, -4, 2, -3, 12, true, 5, 7));
    }

    @Test
    void scoreMatchesReferenceAcrossPlayerGridAndCentre() {
        LoadArea[] areas = {
            LoadArea.NOTHING,
            new LoadArea(true, 0, 0, 0, 0, 6, false, 0, 0),
            new LoadArea(true, 2, -3, 0, -1, 6, true, 12, 12),
            new LoadArea(false, 0, 0, 0, 0, -1, true, -4, 7),
        };
        for (LoadArea area : areas) {
            for (int ring : new int[] {0, ChunkPipeline.DECORATE_RING, ChunkPipeline.TERRAIN_RING}) {
                for (int z = -16; z <= 18; z++) {
                    for (int x = -16; x <= 18; x++) {
                        assertEquals(referenceScore(area, x, z, ring), area.score(x, z, ring));
                    }
                }
            }
        }
    }

    private static long referenceScore(LoadArea area, int x, int z, int ring) {
        int distance = area.distance(x, z);
        if (distance == Integer.MAX_VALUE || distance - ring > area.limit()) return Long.MAX_VALUE;
        int dx = x - area.playerX(), dz = z - area.playerZ();
        if (area.hasPlayer() && Math.max(Math.abs(dx), Math.abs(dz)) - ring <= area.limit())
            return LoadArea.order(dx, dz, ring);
        return LoadArea.order(Math.max(0, distance), 0, ring);
    }
}
