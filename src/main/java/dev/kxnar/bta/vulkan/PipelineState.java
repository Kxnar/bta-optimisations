package dev.kxnar.bta.vulkan;

import static org.lwjgl.opengl.GL11.GL_BACK;
import static org.lwjgl.opengl.GL11.GL_CW;
import static org.lwjgl.vulkan.VK10.VK_COMPARE_OP_LESS_OR_EQUAL;
import static org.lwjgl.vulkan.VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;

/**
 * Everything besides the shader that a Vulkan pipeline is made for. OpenGL lets the game change these one at a
 * time, but Vulkan needs a separate pipeline for each combination.
 *
 * <p>Vertex attributes are packed into longs with one byte per shader location, location 0 in the lowest byte.
 * See {@link #perLocation}.
 *
 * @param colorFormat VkFormat of the colour image, or 0 without one
 * @param depthFormat VkFormat of the depth image, or 0 without one
 * @param topology VkPrimitiveTopology
 * @param cullFace GL_FRONT or GL_BACK, or 0 to draw both sides
 * @param frontFace GL_CW or GL_CCW
 * @param depthCompare VkCompareOp, or {@link #NO_DEPTH_TEST}
 * @param colorMask channels to write, as VkColorComponentFlags
 * @param blendSource OpenGL blend factor, {@link #NO_BLENDING}, or {@link #LOGIC_OPERATION} plus a VkLogicOp.
 *     See {@link #blendFactors}.
 * @param blendDestination like blendSource
 * @param depthBias whether glPolygonOffset applies
 * @param vertexFormats a VkFormat per location
 * @param vertexStrides bytes between vertices per location, plus {@link #PER_INSTANCE}
 * @param vertexOffsets byte offset within a vertex for each location
 * @param pullsVertices the vertex shader reads a storage buffer by itself, and there are no vertex attributes
 * @param features what the fragment shader does. See {@link ShaderFeatures}.
 * @param onlyBackground draws only where nothing has been drawn yet
 */
public record PipelineState(
        int colorFormat,
        int depthFormat,
        int topology,
        int cullFace,
        int frontFace,
        int depthCompare,
        boolean depthWrite,
        int colorMask,
        int blendSource,
        int blendDestination,
        boolean depthBias,
        long vertexFormats,
        long vertexStrides,
        long vertexOffsets,
        boolean pullsVertices,
        int features,
        boolean onlyBackground) {

    static final int NO_DEPTH_TEST = -1;
    static final int NO_BLENDING = -1;
    /** Larger than all {@link #blendFactors}, so it can share a field with them. */
    static final int LOGIC_OPERATION = 1 << 24;

    static final int ALL_CHANNELS = 0b1111;
    /** The highest bit of a stride's byte, for attributes that advance once per instance. Strides are all smaller. */
    static final int PER_INSTANCE = 128;

    private static final int ALPHA_SHIFT = 10;

    /**
     * Puts OpenGL's blend factors for colour and alpha, which are all below 2^10, into one number. If both are the same,
     * it is that factor. Otherwise the one for colour is in bits 0-9, and the one for alpha plus 1 above them. The 1
     * tells an alpha of GL_ZERO from none at all: GL_ONE for colour and GL_ZERO for alpha give 1 | 1 << 10 = 1025.
     */
    static int blendFactors(int color, int alpha) {
        return color == alpha ? color : color | (alpha + 1) << ALPHA_SHIFT;
    }

    static boolean hasSeparateAlpha(int factors) {
        return factors >> ALPHA_SHIFT != 0;
    }

    static int colorFactor(int factors) {
        int lowestTenBits = (1 << ALPHA_SHIFT) - 1;
        return factors & lowestTenBits;
    }

    static int alphaFactor(int factors) {
        return hasSeparateAlpha(factors) ? (factors >> ALPHA_SHIFT) - 1 : factors;
    }

    /** Packs one byte per shader location. */
    static long perLocation(int... values) {
        long packed = 0;
        for (int location = 0; location < values.length; location++) {
            packed |= (long) values[location] << (location * 8);
        }
        return packed;
    }

    /** Takes the byte of one shader location out of {@link #perLocation}. */
    static int byteOf(long packed, int location) {
        return (int) (packed >>> (location * 8)) & 255;
    }

    /** The same state with more shader features. */
    PipelineState withFeatures(int more) {
        return new PipelineState(
                colorFormat,
                depthFormat,
                topology,
                cullFace,
                frontFace,
                depthCompare,
                depthWrite,
                colorMask,
                blendSource,
                blendDestination,
                depthBias,
                vertexFormats,
                vertexStrides,
                vertexOffsets,
                pullsVertices,
                features | more,
                onlyBackground);
    }

    /** Starts from opaque triangles that are visible from both sides and hidden by what is in front of them. */
    static Builder into(int colorFormat, int depthFormat) {
        return new Builder(colorFormat, depthFormat);
    }

    /** Fills all of the image that nothing has been drawn to. The shader needs no vertices. */
    static PipelineState background(int colorFormat, int depthFormat) {
        return into(colorFormat, depthFormat)
                .frontFace(0)
                .withoutDepthTest()
                .onlyBackground()
                .build();
    }

    /** Boxes for {@link OcclusionTests}, which test depth and leave no trace in the image. */
    static PipelineState occlusionTest(int colorFormat, int depthFormat) {
        return into(colorFormat, depthFormat)
                .frontFace(0)
                .withoutDepthWrite()
                .colorMask(0)
                .build();
    }

    static final class Builder {
        private final int colorFormat, depthFormat;
        private int topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
        private int cullFace;
        /** Reversed from OpenGL, because the image of the window is upside down in Vulkan. */
        private int frontFace = GL_CW;

        private int depthCompare = VK_COMPARE_OP_LESS_OR_EQUAL;
        private boolean depthWrite = true;
        private int colorMask = ALL_CHANNELS;
        private int blendSource = NO_BLENDING, blendDestination = NO_BLENDING;
        private long vertexFormats, vertexStrides, vertexOffsets;
        private boolean pullsVertices;
        private int features;
        private boolean onlyBackground;

        private Builder(int colorFormat, int depthFormat) {
            this.colorFormat = colorFormat;
            this.depthFormat = depthFormat;
        }

        Builder topology(int value) {
            topology = value;
            return this;
        }

        Builder cullBackFaces() {
            cullFace = GL_BACK;
            return this;
        }

        Builder frontFace(int value) {
            frontFace = value;
            return this;
        }

        Builder depthCompare(int value) {
            depthCompare = value;
            return this;
        }

        Builder withoutDepthTest() {
            depthCompare = NO_DEPTH_TEST;
            return withoutDepthWrite();
        }

        Builder withoutDepthWrite() {
            depthWrite = false;
            return this;
        }

        Builder colorMask(int value) {
            colorMask = value;
            return this;
        }

        /** Takes OpenGL blend factors. */
        Builder blend(int source, int destination) {
            blendSource = source;
            blendDestination = destination;
            return this;
        }

        Builder vertices(VertexLayout layout) {
            vertexFormats = layout.formats();
            vertexStrides = layout.strides();
            vertexOffsets = layout.offsets();
            return this;
        }

        Builder pullsVertices() {
            pullsVertices = true;
            return this;
        }

        Builder features(int value) {
            features = value;
            return this;
        }

        Builder onlyBackground() {
            onlyBackground = true;
            return this;
        }

        PipelineState build() {
            return new PipelineState(
                    colorFormat,
                    depthFormat,
                    topology,
                    cullFace,
                    frontFace,
                    depthCompare,
                    depthWrite,
                    colorMask,
                    blendSource,
                    blendDestination,
                    false,
                    vertexFormats,
                    vertexStrides,
                    vertexOffsets,
                    pullsVertices,
                    features,
                    onlyBackground);
        }
    }

    /** Formats, strides and offsets of the vertex attributes, each packed by {@link #perLocation}. */
    record VertexLayout(long formats, long strides, long offsets) {
        static final VertexLayout NONE = new VertexLayout(0, 0, 0);
    }
}
