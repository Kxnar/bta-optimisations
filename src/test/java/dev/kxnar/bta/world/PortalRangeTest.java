package dev.kxnar.bta.world;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Leaving out columns that are too far away to have the nearest portal. */
class PortalRangeTest {
    @Test
    void unusableDistancesLeaveNothingOut() {
        assertFalse(PortalRange.outside(-1, 0, 0.5, 0.5, -1));
        assertFalse(PortalRange.outside(1, 0, Double.NaN, 0.5, 1));
    }

    @Test
    void aColumnAtExactlyThisDistanceIsOutside() {
        assertTrue(PortalRange.outside(1, 0, 0.5, 0.5, 256));
        assertFalse(PortalRange.outside(1, 0, 0.5, 0.5, Math.nextUp(256.0)));
    }

    @Test
    void neverLeavesOutAColumnWithANearerBlock() {
        var random = new Random(222);
        for (int i = 0; i < 12000; i++) {
            int cx = random.nextInt(4000000) - 2000000, cz = random.nextInt(4000000) - 2000000;
            double x = cx * 16 + random.nextDouble() * 272 - 128, z = cz * 16 + random.nextDouble() * 272 - 128;
            double nearest = Double.POSITIVE_INFINITY;
            for (int tx = 0; tx < 16; tx++)
                for (int tz = 0; tz < 16; tz++) {
                    double dx = cx * 16 + tx + 0.5 - x, dz = cz * 16 + tz + 0.5 - z;
                    nearest = Math.min(nearest, dx * dx + dz * dz);
                }
            assertFalse(PortalRange.outside(cx, cz, x, z, Math.nextUp(nearest)));
        }
    }
}
