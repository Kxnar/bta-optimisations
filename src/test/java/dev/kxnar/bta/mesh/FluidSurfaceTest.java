package dev.kxnar.bta.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.joml.Vector3d;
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

    @Test
    void allOpenFluidSlopesMatchBtaIncludingStillWater() {
        var scratch = new Vector3d();
        for (int neighbours = 0; neighbours < 1 << 16; neighbours++) {
            int w = neighbours & 15, n = neighbours >> 4 & 15, e = neighbours >> 8 & 15, s = neighbours >> 12;
            int centre = neighbours >> 4 & 7;
            var flow = new Vector3d()
                    .add(centre - (w >= 8 ? 0 : w), 0, 0)
                    .add(0, 0, centre - (n >= 8 ? 0 : n))
                    .add((e >= 8 ? 0 : e) - centre, 0, 0)
                    .add(0, 0, (s >= 8 ? 0 : s) - centre)
                    .normalize();
            double expected = flow.x == 0 && flow.z == 0 ? -1000.0 : Math.atan2(flow.z, flow.x);
            assertEquals(expected, FluidSurface.slopeOf(scratch, w, n, e, s));
        }
    }
}
