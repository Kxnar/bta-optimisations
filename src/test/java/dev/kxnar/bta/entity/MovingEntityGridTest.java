package dev.kxnar.bta.entity;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Which cells of the grid a range of coordinates touches. There may be too many, but never too few. */
class MovingEntityGridTest {
    @Test
    void coversEveryPointOfARange() {
        var random = new Random(971);
        for (int i = 0; i < 300000; i++) {
            double x = random.nextInt(64000000) - 32000000;
            double a = x - (i % 5 == 0 ? 0 : random.nextDouble() * 20);
            double b = x + (i % 3 == 0 ? 0 : random.nextDouble() * 20);
            int mask = MovingEntityGrid.coverage(a, b);
            assertTrue((mask & MovingEntityGrid.coverage(a, a)) != 0);
            assertTrue((mask & MovingEntityGrid.coverage(b, b)) != 0);
            assertTrue((mask & MovingEntityGrid.coverage(x, x)) != 0);
            assertTrue((MovingEntityGrid.coverage(a, x) & MovingEntityGrid.coverage(x, b)) != 0);
        }
    }

    @Test
    void coversTheExpectedCells() {
        assertTrue(MovingEntityGrid.coverage(-.001, 0) == 32769);
        assertTrue(MovingEntityGrid.coverage(15.25, 17) == 32771);
        assertTrue(MovingEntityGrid.coverage(-16, -2) == 32767);
        assertTrue(MovingEntityGrid.coverage(0, 1) == 3);
        assertTrue(MovingEntityGrid.coverage(0.5, 0.5) == 1);
        assertTrue(MovingEntityGrid.coverage(0, 16) == 65535);
        assertTrue(MovingEntityGrid.coverage(0, Double.NaN) == 65535);
        assertTrue(MovingEntityGrid.coverage(1, -1) == 65535);
        assertTrue(MovingEntityGrid.coverage(-Double.MAX_VALUE, Double.MAX_VALUE) == 65535);
    }
}
