package dev.kxnar.bta.vulkan;

/**
 * Bits of {@link PipelineState#features}. They become specialisation constants of the fragment shader, so the driver
 * compiles a version without the branches that are not needed.
 *
 * <p>Bits 0-1 are a mode of {@link ColourGrade}, bits 2-3 one of {@link GammaCurve}, bits 4-7 the switches below, and
 * bits 8-9 the fog. {@code ColourGrade.FULL | gamma(GammaCurve.READ) | NO_HOLES} is 1 | 2 << 2 | 1 << 5 = 41.
 */
final class ShaderFeatures {
    private ShaderFeatures() {}

    private static final int MODE_MASK = 3;
    private static final int GAMMA_SHIFT = 2;

    /** Leave out pixels that would change neither colour nor depth. */
    static final int SKIP_INVISIBLE = 1 << 4;
    /** Every quad covers all of its pixels, so none has to be discarded. */
    static final int NO_HOLES = 1 << 5;
    /** The quads say whether they glow or have a colour mask, so the shader need not look that up. */
    static final int QUAD_FLAGS = 1 << 6;
    /** The block texture alone decides whether a pixel is transparent. */
    static final int ALPHA_FROM_TEXTURE = 1 << 7;

    private static final int FOG_SHIFT = 8;

    /** Terrain textures have only one mipmap level, so implicit derivatives are unnecessary. */
    static final int NO_MIPMAPS = 1 << 10;
    /** Lightmap strength is 1, skipping the blend with white. */
    static final int FULL_LIGHTMAP = 1 << 11;
    /** Depth-only pass: return right after the alpha-test discard. */
    static final int ONLY_DEPTH = 1 << 12;
    /** Final pass gamma exponent is 0.5, so sqrt replaces pow. */
    static final int SQRT_GAMMA = 1 << 13;
    /** World post-pass applies BTA's red-only helmet effect. */
    static final int RED_EFFECT = 1 << 14;

    static int gamma(int mode) {
        return mode << GAMMA_SHIFT;
    }

    static int gammaMode(int features) {
        return features >> GAMMA_SHIFT & MODE_MASK;
    }

    static int gradeMode(int features) {
        return features & MODE_MASK;
    }

    /** @param mode the ordinal of BTA's FogManager.FogState.Mode */
    static int fog(int mode) {
        return mode << FOG_SHIFT;
    }

    static int fogMode(int features) {
        return features >> FOG_SHIFT & MODE_MASK;
    }
}
