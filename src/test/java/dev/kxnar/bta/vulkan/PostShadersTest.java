package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PostShadersTest {
    @Test
    void sqrtMatchesPowHalfForEveryByteValue() {
        for (int i = 0; i <= 255; i++) {
            float c = i / 255.0f;
            int expected = i == 0 ? 0 : Math.round((float) Math.pow(c, 0.5f) * 255.0f);
            int actual = Math.round((float) Math.sqrt(c) * 255.0f);
            assertEquals(expected, actual, "mismatch at byte " + i);
        }
    }

    @Test
    void shaderFeatureBitsDoNotOverlap() {
        int all = ShaderFeatures.gamma(3)
                | ColourGrade.LINEAR
                | ShaderFeatures.SKIP_INVISIBLE
                | ShaderFeatures.NO_HOLES
                | ShaderFeatures.QUAD_FLAGS
                | ShaderFeatures.ALPHA_FROM_TEXTURE
                | ShaderFeatures.fog(3)
                | ShaderFeatures.NO_MIPMAPS
                | ShaderFeatures.FULL_LIGHTMAP
                | ShaderFeatures.ONLY_DEPTH
                | ShaderFeatures.SQRT_GAMMA
                | ShaderFeatures.RED_EFFECT;
        assertEquals(3, ShaderFeatures.gammaMode(all));
        assertEquals(ColourGrade.LINEAR, ShaderFeatures.gradeMode(all));
        assertEquals(3, ShaderFeatures.fogMode(all));
        int[] flags = {
            ShaderFeatures.SKIP_INVISIBLE,
            ShaderFeatures.NO_HOLES,
            ShaderFeatures.QUAD_FLAGS,
            ShaderFeatures.ALPHA_FROM_TEXTURE,
            ShaderFeatures.NO_MIPMAPS,
            ShaderFeatures.FULL_LIGHTMAP,
            ShaderFeatures.ONLY_DEPTH,
            ShaderFeatures.SQRT_GAMMA,
            ShaderFeatures.RED_EFFECT
        };
        int seen = ShaderFeatures.gamma(3) | 3 | ShaderFeatures.fog(3);
        for (int flag : flags) {
            assertEquals(0, seen & flag, "overlapping feature bit " + flag);
            seen |= flag;
        }
    }

    @Test
    void linearFogSkipBoundNeverSkipsInsideFogBand() {
        double width = 1920, height = 1080;
        double fovY = Math.toRadians(90);
        double aspect = width / height;
        double m11 = 1.0 / Math.tan(fovY / 2.0);
        double m00 = m11 / aspect;
        double scaleX = 2 / width / m00, scaleY = 2 / height / m11;
        double startX = -1.0 / m00, startY = -1.0 / m11;
        double maxX = Math.max(Math.abs(startX), Math.abs(startX + width * scaleX));
        double maxY = Math.max(Math.abs(startY), Math.abs(startY + height * scaleY));
        double maxDirLen = Math.sqrt(maxX * maxX + maxY * maxY + 1.0);
        float fogStart = 288.0f, fogEnd = 384.0f;
        float fogScale = 1.0f / (fogEnd - fogStart);
        float fogBias = -fogStart * fogScale;
        float noFogW = (float) (maxDirLen / fogStart * 1.001);
        float fogStartSq = fogStart * fogStart * 0.999f;

        // Every pixel at the screen corners with w >= noFogW must have distance < fogStart.
        for (double px : new double[] {0.5, width - 0.5}) {
            for (double py : new double[] {0.5, height - 0.5}) {
                double dx = px * scaleX + startX, dy = py * scaleY + startY;
                double dirLenSq = dx * dx + dy * dy + 1.0;
                double distAtNoFogW = Math.sqrt(dirLenSq) / noFogW;
                assertTrue(distAtNoFogW * fogScale + fogBias <= 0.0);
                double wAtSqBound = Math.sqrt(dirLenSq / fogStartSq);
                double distAtSqBound = Math.sqrt(dirLenSq) / wAtSqBound;
                assertTrue(distAtSqBound * fogScale + fogBias <= 0.0);
            }
        }
    }
}
