package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class FluidSurfaceTest {
    /** The part of BTA's getFluidHeight that is left if all four blocks are the same fluid with air above. */
    private static float heightInBta(int... data) {
        int count = 0;
        float height = 0;
        for (int each : data) {
            float depth = ((each >= 8 ? 0 : each) + 1) / 8.0f;
            if (each >= 8 || each == 0) {
                height += depth * 10.0f;
                count += 10;
            }
            height += depth;
            count++;
        }
        return Math.max(1.0f - height / (float) count, 0.015f);
    }

    @Test
    void everyCornerIsExactlyAsHighAsInBta() {
        for (int corner = 0; corner < 1 << 16; corner++) {
            int a = corner & 15, b = corner >> 4 & 15, c = corner >> 8 & 15, d = corner >> 12;
            assertEquals(heightInBta(a, b, c, d), FluidSurface.cornerHeight(a, b, c, d), 0);
        }
    }

    @Test
    void theShallowestFluidIsStillVisible() {
        assertEquals(0.015f, FluidSurface.cornerHeight(7, 7, 7, 7));
    }
}
