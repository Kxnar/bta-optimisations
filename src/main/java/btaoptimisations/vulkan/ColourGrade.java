package btaoptimisations.vulkan;

import static org.lwjgl.opengl.GL11.GL_DST_ALPHA;
import static org.lwjgl.opengl.GL11.GL_ONE;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;

import java.util.Arrays;
import net.minecraft.client.render.PostProcessingManager.PostProcessingConfig;

/**
 * Does BTA's colour correction in each shader that draws the world, in place of a pass over the finished picture. Only
 * with colours=fast.
 *
 * <p>All of its settings together are one matrix and a constant. Correcting two colours and then blending them gives
 * the same as blending them first, so the order does not matter. A draw that adds light must not add the constant once
 * more, and one that only darkens what is there needs no correction.
 */
public final class ColourGrade {
    private ColourGrade() {}

    /** What a shader does with its colour: nothing, all of it, or without the constant. */
    static final int NONE = 0, FULL = 1, LINEAR = 2;
    /** Three rows, one each for red, green and blue. Each has three factors for red, green and blue, and a constant. */
    static final float[] rows = new float[12];

    static boolean active;
    /** Changes with the values. */
    static int version;

    private static final float[] newRows = new float[12];

    /** How much each channel adds to the brightness that the eye sees, as in Rec. 709 and in BTA's shader. */
    private static final float RED_WEIGHT = .2126f, GREEN_WEIGHT = .7152f, BLUE_WEIGHT = .0722f;

    /**
     * Whether BTA's pass would leave every byte as it is.
     * @param onlyRed whether BTA shows the world in shades of red
     */
    public static boolean changesNothing(PostProcessingConfig config, boolean onlyRed) {
        return !onlyRed
                && config.brightness == 0
                && config.contrast == 0
                && config.exposure == 0
                && config.saturation == 0
                && config.rMod == 1
                && config.gMod == 1
                && config.bMod == 1;
    }

    /** Until {@link #end}, everything drawn to the redirected world image is corrected. */
    public static void begin(PostProcessingConfig config, boolean onlyRed) {
        // Brightness, contrast and exposure, as scale and offset per channel.
        float exposure = 1 + config.exposure, scale = exposure * (1 + config.contrast);
        float offset = scale * config.brightness + exposure * (.5f - (1 + config.contrast) * .5f);
        float colour = 1 + config.saturation, grey = 1 - colour;
        for (int i = 0; i < 3; i++) {
            float tint =
                    onlyRed ? (i == 0 ? config.rMod : 0) : i == 0 ? config.rMod : i == 1 ? config.gMod : config.bMod;
            for (int j = 0; j < 3; j++) {
                float weight = j == 0 ? RED_WEIGHT : j == 1 ? GREEN_WEIGHT : BLUE_WEIGHT;
                newRows[4 * i + j] = tint * scale * (grey * weight + (i == j ? colour : 0));
            }
            newRows[4 * i + 3] = tint * offset * (grey * (RED_WEIGHT + GREEN_WEIGHT + BLUE_WEIGHT) + colour);
        }
        if (!Arrays.equals(newRows, rows)) {
            System.arraycopy(newRows, 0, rows, 0, 12);
            version++;
        }
        active = true;
    }

    public static void end() {
        active = false;
    }

    /** What to do for a draw that blends like this. The arguments are {@link PipelineState#blendFactors}. */
    static int mode(boolean blends, int destination) {
        if (!blends) return FULL;
        return switch (PipelineState.colorFactor(destination)) {
            case GL_ONE_MINUS_SRC_ALPHA -> FULL;
            case GL_ONE, GL_DST_ALPHA -> LINEAR;
            default -> NONE;
        };
    }

    static float apply(int channel, float r, float g, float b) {
        int i = channel * 4;
        return Math.max(0, Math.min(1, rows[i] * r + rows[i + 1] * g + rows[i + 2] * b + rows[i + 3]));
    }
}
