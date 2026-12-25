package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.gpu;
import static btaoptimisations.vulkan.VulkanDevice.need;
import static org.lwjgl.opengl.GL41.*;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * What the game has set up through OpenGL. OpenGL has one global state that every draw uses, so this class does too.
 * {@link OpenGlOnVulkan} changes it, and {@link DrawCalls} turns it into what Vulkan needs when something is drawn.
 */
final class OpenGlState {
    private OpenGlState() {}

    // Switches of glEnable and glDisable.
    static boolean depthTest, culling, blending, scissorTest, polygonOffset, logicOperation;

    static boolean depthWrite = true;
    static int depthFunction = GL_LESS;
    static int culledFace = GL_BACK, frontFace = GL_CCW;
    /** The channels to write, as VkColorComponentFlags. */
    static int colorMask = PipelineState.ALL_CHANNELS;
    /** See {@link PipelineState#blendFactors}. */
    static int blendSource = GL_ONE, blendDestination = GL_ZERO;

    static int logicFunction = GL_COPY;
    static float offsetSlope, offsetUnits;
    static float clearRed, clearGreen, clearBlue, clearAlpha, clearDepth = 1;
    /** Left, bottom, width and height. */
    static final int[] viewport = new int[4], scissor = new int[4];

    // Numbers of the objects in use. 0 means none, or the window in the case of framebuffers.
    static int program, vertexArray, readFramebuffer, drawFramebuffer, renderbuffer;

    /** The texture unit that glBindTexture and glTexImage2D refer to, and the texture in each unit. */
    static int textureUnit;

    static final int[] boundTextures = new int[32];

    /** The buffer in use for each kind, such as GL_ARRAY_BUFFER. */
    static final Int2IntOpenHashMap boundBuffers = new Int2IntOpenHashMap();

    /** What glBindBufferRange has put into each slot for uniform blocks. */
    static final OpenGlBuffer[] uniformBuffers = new OpenGlBuffer[32];

    static final int[] uniformOffsets = new int[32], uniformSizes = new int[32];

    /** The value of each vertex attribute while it is disabled. */
    static final float[][] attributeValues = new float[VertexArray.MAX_ATTRIBUTES][];

    static {
        for (int i = 0; i < attributeValues.length; i++) attributeValues[i] = new float[] {0, 0, 0, 1};
    }

    // All objects by their number. Renderbuffers are textures that no shader reads.
    static final Int2ObjectOpenHashMap<ShaderProgram.Stage> shaders = new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<ShaderProgram> programs = new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<VulkanTexture> textures = new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<OpenGlBuffer> buffers = new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<VertexArray> vertexArrays = new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<RenderTarget> framebuffers = new Int2ObjectOpenHashMap<>();
    private static int lastNumber;

    /** Numbers are never used twice, not even for objects of another kind. */
    static int newNumber() {
        return ++lastNumber;
    }

    static ShaderProgram currentProgram() {
        return programs.get(program);
    }

    /** The texture that this unit has for a shader, or null. */
    static VulkanTexture textureOfUnit(int unit) {
        return textures.get(boundTextures[unit]);
    }

    /** The texture that glTexImage2D and its relatives refer to. */
    static VulkanTexture currentTexture() {
        VulkanTexture texture = textureOfUnit(textureUnit);
        need(texture != null, "no texture is bound");
        return texture;
    }

    static OpenGlBuffer currentBuffer(int kind) {
        OpenGlBuffer buffer = buffers.get(boundBuffers.get(kind));
        need(buffer != null, "no buffer is bound");
        return buffer;
    }

    /** Whether glLogicOp decides the colours, which takes the place of blending. */
    static boolean usesLogicOperation() {
        return logicOperation && gpu.hasLogicOperations;
    }

    static void release() {
        for (var buffer : buffers.values()) buffer.free();
        for (var texture : textures.values()) texture.release();
        for (var program : programs.values()) program.release();
    }
}
