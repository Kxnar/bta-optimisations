package dev.kxnar.bta.mesh;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class QuadFacingTest {
    @Test
    void packedBoxGivesTheSameAnswer() {
        var random = new Random(0x7e44);
        for (int i = 0; i < 2_000_000; i++) {
            int low = random.nextInt() & 0x1f1f1f1f, high = random.nextInt() & 0x1f1f;
            // Half of them exactly on a limit.
            float x = random.nextInt(80) - 40, y = random.nextInt(80) - 40, z = random.nextInt(80) - 40;
            if (i % 2 == 0) {
                x += random.nextFloat();
                y += random.nextFloat();
                z += random.nextFloat();
            }
            assertTrue(QuadFacing.visible(x, y, z, low, high)
                    == QuadFacing.visible(
                            x,
                            y,
                            z,
                            (byte) low,
                            (byte) (low >> 8),
                            (byte) (low >> 16),
                            (byte) (low >> 24),
                            (byte) high,
                            (byte) (high >> 8)));
        }
    }
}
