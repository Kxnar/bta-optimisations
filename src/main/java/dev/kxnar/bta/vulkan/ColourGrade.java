package dev.kxnar.bta.vulkan;

import java.util.Arrays;
import net.minecraft.client.render.PostProcessingManager.PostProcessingConfig;

/**
 * BTA's colour correction as one affine map, applied by each world shader in
 * place of a separate pass over the finished image. The map of a blend is the
 * blend of the mapped colours, so the order does not matter. An additive source
 * leaves out the constant part, and one that only scales what is there needs no map.
 */
public final class ColourGrade {
    private ColourGrade() {}

    static final int NONE = 0, FULL = 1, LINEAR = 2;
    /** Three rows of x y z and constant. */
    static final float[] rows = new float[12];

    static boolean active;
    /** Changes with the values. */
    static int version;

    private static final float[] next = new float[12];

    /** Whether BTA's pass would leave every byte as it is. */
    public static boolean nothing(PostProcessingConfig config, boolean red) {
        return !red
                && config.brightness == 0
                && config.contrast == 0
                && config.exposure == 0
                && config.saturation == 0
                && config.rMod == 1
                && config.gMod == 1
                && config.bMod == 1;
    }

    /** Until {@link #end}, everything drawn to the redirected world image is corrected. */
    public static void begin(PostProcessingConfig config, boolean red) {
        // Brightness, contrast and exposure, as scale and offset per channel.
        float exposure = 1 + config.exposure, scale = exposure * (1 + config.contrast);
        float offset = scale * config.brightness + exposure * (.5f - (1 + config.contrast) * .5f);
        float colour = 1 + config.saturation, grey = 1 - colour;
        for (int i = 0; i < 3; i++) {
            float tint = red ? (i == 0 ? config.rMod : 0) : i == 0 ? config.rMod : i == 1 ? config.gMod : config.bMod;
            for (int j = 0; j < 3; j++) {
                float weight = j == 0 ? .2126f : j == 1 ? .7152f : .0722f;
                next[4 * i + j] = tint * scale * (grey * weight + (i == j ? colour : 0));
            }
            next[4 * i + 3] = tint * offset * (grey * (.2126f + .7152f + .0722f) + colour);
        }
        if (!Arrays.equals(next, rows)) {
            System.arraycopy(next, 0, rows, 0, 12);
            version++;
        }
        active = true;
    }

    public static void end() {
        active = false;
    }

    static int mode(boolean blend, int src, int dst) {
        dst &= 1023;
        if (!blend || dst == 771) return FULL;
        return dst == 1 || dst == 772 ? LINEAR : NONE;
    }

    static float map(int channel, float r, float g, float b) {
        int i = channel * 4;
        return Math.max(0, Math.min(1, rows[i] * r + rows[i + 1] * g + rows[i + 2] * b + rows[i + 3]));
    }
}
