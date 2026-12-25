package dev.kxnar.bta.vulkan;

/**
 * Bits of {@link PipelineState#features}. They become specialisation constants of the fragment shader, so the driver
 * compiles a version without the branches that are not needed.
 *
 * <p>Bits 0 and 1 hold a mode of {@link ColourGrade}, and bits 2 and 3 one of {@link GammaCurve}.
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
    /** Some quads cover several blocks and repeat their texture. Only with greedy=true. */
    static final int MERGED_QUADS = 1 << 8;
    /** The block atlas has mipmaps. Only matters for merged quads. */
    static final int ATLAS_MIPMAPS = 1 << 9;
    /** The lightmap applies at full strength. */
    static final int FULL_LIGHTMAP = 1 << 10;

    private static final int FOG_SHIFT = 11;
    /** The shader reads the fog mode from its parameters. */
    private static final int FOG_FROM_PARAMETERS = 3;

    static int gamma(int mode) {
        return mode << GAMMA_SHIFT;
    }

    static int gammaMode(int features) {
        return features >> GAMMA_SHIFT & MODE_MASK;
    }

    static int gradeMode(int features) {
        return features & MODE_MASK;
    }

    /** The bits that the terrain shader reads as btaFast, from {@link #QUAD_FLAGS} up. */
    static int terrainBits(int features) {
        return features >> 6 & 127;
    }

    /** The fog and lightmap that {@link TerrainShaders} found in the game's current state. */
    static int currentLighting() {
        int mode = TerrainShaders.fogMode;
        int fog = mode >= 0 && mode <= 2 ? mode : FOG_FROM_PARAMETERS;
        return fog << FOG_SHIFT | (TerrainShaders.fullLight ? FULL_LIGHTMAP : 0);
    }
}
