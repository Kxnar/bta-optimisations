package btaoptimisations.vulkan;

/**
 * Where shaders find their data. The translated shaders contain the same numbers. All programs share one layout, so
 * what one draw has bound stays valid for the next one with another program.
 */
final class ShaderBindings {
    private ShaderBindings() {}

    /** The uniforms of a program, all in one block. */
    static final int UNIFORMS = 0;
    /** BTA's uniform blocks, see {@link ShaderProgram#BLOCKS}. */
    static final int BLOCKS = 1;

    static final int TEXTURES = 4;
    static final int MAX_TEXTURES = 8;
    /** A buffer that the vertex shader reads by itself, such as packets of terrain. */
    static final int VERTEX_STORAGE = 12;
    /** Lists of draws that {@link OcclusionTests} turn on and off. */
    static final int DRAW_LISTS = 13;
    /** The image that is being drawn to, for {@link GammaCurve#READ}. Only with that extension. */
    static final int IMAGE_BELOW = 14;

    static final int COUNT = 15;

    // Push constants of the fragment shader, by their offset in bytes.

    /** {@link RenderTarget#flippedHeight}. */
    static final int FLIPPED_HEIGHT = 0;
    /** {@link GammaCurve#power} and one over it. */
    static final int GAMMA = 8;
    /** {@link ColourGrade#rows}. */
    static final int COLOUR_GRADE = 16;
    /** The colour of the background. */
    static final int FILL_COLOUR = 64;

    static final int CONSTANT_BYTES = 80;
}
