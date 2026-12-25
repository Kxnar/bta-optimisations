package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Which sides of a box can be seen, against asking for each side in turn. */
class QuadFacingTest {
    @Test
    void onlySidesThatFaceTheCameraAreVisible() {
        var random = new Random(0x7e44);
        for (int i = 0; i < 500_000; i++) {
            int lowX = random.nextInt(16), lowY = random.nextInt(16), lowZ = random.nextInt(16);
            int highX = lowX + random.nextInt(17), highY = lowY + random.nextInt(17), highZ = lowZ + random.nextInt(17);
            // Half of them are exactly on a limit.
            float fraction = i % 2 == 0 ? random.nextFloat() : 0;
            float x = random.nextInt(80) - 40 + fraction, y = random.nextInt(80) - 40, z = random.nextInt(80) - 40;
            long bounds = MeshBounds.of(lowX, lowY, lowZ, highX, highY, highZ);

            int visible = QuadFacing.visible(x, y, z, bounds);
            for (int place = 0; place < QuadFacing.COUNT; place++) {
                // With one block of tolerance.
                boolean expected = switch (QuadFacing.ORDER[place]) {
                    case 0 -> x < highX + 1;
                    case 1 -> x > lowX - 1;
                    case 2 -> y < highY + 1;
                    case 3 -> y > lowY - 1;
                    case 4 -> z < highZ + 1;
                    case 5 -> z > lowZ - 1;
                    default -> true;
                };
                assertEquals(expected, (visible >> place & 1) != 0, "place " + place);
            }
        }
    }

    @Test
    void facingFollowsFromTheOrderOfTheCorners() {
        // The top of a block, seen from above and from below.
        float[] up = {0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0};
        float[] down = {0, 1, 0, 1, 1, 0, 1, 1, 1, 0, 1, 1};
        float[] slanted = {0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 0};
        assertEquals(3, QuadFacing.of(up));
        assertEquals(2, QuadFacing.of(down));
        assertEquals(QuadFacing.OTHER, QuadFacing.of(slanted));
    }
}
