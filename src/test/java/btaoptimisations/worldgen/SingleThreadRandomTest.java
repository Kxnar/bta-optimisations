package btaoptimisations.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Our copy of java.util.Random without its lock. */
class SingleThreadRandomTest {
    @Test
    void drawsLikeJava() {
        var seeds = new Random(0x71ce);
        for (int i = 0; i < 200; i++) {
            long seed = i == 0 ? Long.MIN_VALUE : i == 1 ? -1 : seeds.nextLong();
            var original = new Random(seed);
            var fast = new SingleThreadRandom(seed);
            for (int j = 0; j < 2000; j++) {
                int bound = seeds.nextInt(300) + 1, y = seeds.nextInt(12);
                switch (seeds.nextInt(8)) {
                    case 0 -> {
                        assertTrue(fast.nextInt(bound) == original.nextInt(bound));
                    }
                    case 1 -> {
                        assertTrue(fast.nextFloat() == original.nextFloat());
                    }
                    case 2 -> {
                        assertTrue(fast.nextDouble() == original.nextDouble());
                    }
                    case 3 -> {
                        assertTrue(fast.nextLong() == original.nextLong());
                    }
                    case 4 -> {
                        assertTrue(fast.nextGaussian() == original.nextGaussian());
                    }
                    case 5 -> {
                        assertTrue(fast.reaches(y, 6) == (y >= 6 - original.nextInt(3)));
                    }
                    case 6 -> {
                        assertTrue(fast.within(y, 6) == (y <= 6 - original.nextInt(3)));
                    }
                    default -> {
                        fast.setSeed(bound);
                        original.setSeed(bound);
                    }
                }
            }
        }
    }

    @Test
    void skipsAndRejectsLikeJava() {
        for (long seed : RejectedDraws.seeds()) {
            var original = new Random(seed);
            var fast = new SingleThreadRandom(seed);
            for (int i = 0; i < 12; i++) assertEquals(5 >= 6 - original.nextInt(3), fast.reaches(5, 6));
            assertEquals(original.nextInt(), fast.nextInt());
            for (int bound : new int[] {3, 5})
                for (int count : new int[] {0, 1, 4, 7, 8, 16}) {
                    var stepped = new Random(seed);
                    var skipped = new SingleThreadRandom(seed);
                    for (int i = 0; i < count; i++) stepped.nextInt(bound);
                    skipped.skip(count, bound);
                    assertEquals(stepped.nextInt(), skipped.nextInt());
                }
        }
    }
}
