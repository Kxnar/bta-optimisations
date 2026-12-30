package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.opengl.GL20.GL_FRAGMENT_SHADER;
import static org.lwjgl.opengl.GL20.GL_VERTEX_SHADER;
import static org.lwjgl.opengl.GL32.GL_GEOMETRY_SHADER;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_fragment_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_geometry_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_vertex_shader;
import static org.lwjgl.vulkan.VK10.vkDestroyShaderModule;

import dev.kxnar.bta.texture.ShaderSources;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.lwjgl.system.MemoryStack;

/**
 * A shader program of the game, translated from OpenGL's GLSL to Vulkan's.
 *
 * <p>Vulkan has no single uniforms, so they all go into one block, in the order in which the stages declare them. The
 * location that the game gets for a uniform is its offset in that block. See {@link ShaderBindings} for the rest.
 */
public final class ShaderProgram {
    /** A shader as the game has made it, before it is part of a program. */
    static final class Stage {
        /** GL_VERTEX_SHADER, GL_FRAGMENT_SHADER or GL_GEOMETRY_SHADER. */
        final int type;

        String source;

        Stage(int type) {
            this.type = type;
        }

        /** Where the program has its module. */
        int index() {
            return switch (type) {
                case GL_VERTEX_SHADER -> VERTEX;
                case GL_FRAGMENT_SHADER -> FRAGMENT;
                case GL_GEOMETRY_SHADER -> GEOMETRY;
                default -> throw new IllegalStateException("shader type " + type);
            };
        }
    }

    static final int VERTEX = 0, FRAGMENT = 1, GEOMETRY = 2;

    /** Uniform blocks that BTA's shaders have in common. */
    static final String[] BLOCKS = {"Matrices", "FogState", "Bones"};
    /** Locations from here on stand for textures, and all below for offsets in {@link #uniforms}. */
    static final int FIRST_TEXTURE = 4096;

    private static final int MAX_UNIFORM_BYTES = 2048;

    // What was attached and linked.

    final List<Stage> stages = new ArrayList<>();
    /** VkShaderModule by {@link #VERTEX}, {@link #FRAGMENT} and {@link #GEOMETRY}, or 0. */
    final long[] modules = new long[3];
    /** For profiling and error messages. "font" also matters to {@link GammaCurve}. */
    String name = "";
    /** A hash of all sources for {@link PipelineHistory}, or 0. */
    long identity;

    // Uniforms.

    final HashMap<String, Integer> uniformLocations = new HashMap<>();
    final ByteBuffer uniforms = ByteBuffer.allocate(MAX_UNIFORM_BYTES).order(ByteOrder.nativeOrder());
    int uniformBytes;
    /** Whether {@link #uniforms} may have changed since the last draw. */
    boolean uniformsChanged;
    /** Null until the first draw that BTA sets uniforms for. */
    StandardUniforms standardUniforms;

    /** For each of {@link #BLOCKS}, whether this program has it, and which slot of glBindBufferRange it uses. */
    final boolean[] usesBlock = new boolean[BLOCKS.length];

    final int[] blockSlots = new int[BLOCKS.length];

    int textureCount;
    /** The texture unit of each texture. */
    final int[] textureUnits;

    // Vertices.

    /** A bit for each attribute that the vertex shader has. */
    int vertexLocations;
    /** The locations of colours and texture coordinates, or -1. */
    int colourLocation = -1, textureLocation = -1;
    /** Whether the vertices are those of BTA's terrain. */
    boolean readsTerrainVertices;
    /** The vertex stage that reads quads from a buffer by itself, or 0. */
    long packetModule;

    // Shortcuts.

    /** Our program with the same result as this one, for BTA's own terrain shader. */
    ShaderProgram terrainReplacement;
    /** Specialized fullscreen replacement for BTA's post-processing shaders. */
    PostShaders.Replacement postReplacement;
    /** The fragment stage if it can do the work of BTA's passes over the picture, for {@link GammaCurve}. */
    String fragmentSource;
    /** The same stage for {@link GammaCurve#READ}. */
    private long readingModule;
    /** See {@link GammaCurve#alphaParts}. */
    int alphaParts = -1;
    /** Whether this is BTA's own last pass, or its pass over the world. */
    private boolean isLastPass, isWorldPass;

    /** What {@link PipelineLibrary} has found for the last draw. */
    PipelineState lastState;

    long lastPipeline;

    ShaderProgram() {
        this(new int[ShaderBindings.MAX_TEXTURES]);
    }

    /** @param textureUnits shared with another program, so that it finds the same textures */
    ShaderProgram(int[] textureUnits) {
        this.textureUnits = textureUnits;
    }

    // ---- Uniforms.

    /** The values of the last upload. The GPU's memory is slow to read, so this is what to compare with. */
    private final byte[] uploadedUniforms = new byte[MAX_UNIFORM_BYTES];

    private int uploadOffset;
    private long uploadedIn = -1;

    /** Copies the uniforms to where this submission's draws can read them. Returns the offset. */
    int uploadUniforms() {
        byte[] values = uniforms.array();
        boolean isUploaded = uploadedIn == submissions.number()
                && (!uniformsChanged || Arrays.equals(uploadedUniforms, 0, uniformBytes, values, 0, uniformBytes));
        uniformsChanged = false;
        if (isUploaded) return uploadOffset;
        uploadOffset = submissions.reserve(uniformBytes, gpu.uniformAlignment);
        uploadedIn = submissions.number();
        submissions.data().put(uploadOffset, values, 0, uniformBytes);
        System.arraycopy(values, 0, uploadedUniforms, 0, uniformBytes);
        return uploadOffset;
    }

    // ---- Translating.

    private static final Pattern UNIFORM = Pattern.compile("(?m)^\\s*uniform\\s+(\\w+)\\s+(\\w+)\\s*;");
    private static final Pattern INPUT =
            Pattern.compile("layout\\s*\\(location\\s*=\\s*(\\d+)\\)\\s+in\\s+(\\w+)\\s+(\\w+)");
    /** What one stage hands to the next. */
    private static final Pattern VARYING = Pattern.compile("(?m)^(in|out) (vec[234]|float|int) (\\w+);");

    /** SHA-256 of BTA's own fragment shaders, see {@link ShaderSources#digest}. */
    private static final String LAST_PASS = "cea39ca3fa23f91b5abd3ac14fa6ce4a3dc05895eb0f3ed5cc28c7583b6d0959";

    private static final String WORLD_PASS = "b11307753918356349a748cb44c067db13230847efeabf7e2ef8a35fd7d8e967";

    /** glLinkProgram */
    void link() {
        for (var stage : stages) {
            if (stage.type == GL_VERTEX_SHADER) readsTerrainVertices = stage.source.contains("aLightShade");
        }
        String header = "#version 450\n" + declareUniforms();
        var varyings = new HashMap<String, Integer>();
        try (var stack = MemoryStack.stackPush()) {
            for (var stage : stages) {
                String source = translate(stage.source);
                switch (stage.index()) {
                    case VERTEX -> {
                        if (readsTerrainVertices) {
                            String fromMeshes = MeshPacketShader.from(
                                    TERRAIN_INPUTS.matcher(source).replaceAll(""));
                            fromMeshes = header + numberVaryings(fromMeshes, VERTEX, varyings);
                            packetModule = ShaderCache.module(stack, fromMeshes, shaderc_vertex_shader, "terrain");
                            source = unpackTerrainInputs(source);
                        }
                        findInputs(source);
                    }
                    case FRAGMENT -> {
                        recognizeFragmentStage(stage.source);
                        source = withPassesOfBta(source);
                    }
                    default -> {}
                }
                source = header + numberVaryings(source, stage.index(), varyings);
                if (stage.type == GL_FRAGMENT_SHADER && source.contains("void btaFinish()")) fragmentSource = source;
                identity = identity * HASH_PRIME + hash(source);
                modules[stage.index()] = ShaderCache.module(stack, source, kind(stage), "bta");
            }
            if (packetModule != 0) terrainReplacement = TerrainShaders.replacementFor(stack, this);
            if (isWorldPass || isLastPass) postReplacement = PostShaders.replacementFor(stack, this);
        }
    }

    private static int kind(Stage stage) {
        return switch (stage.index()) {
            case VERTEX -> shaderc_vertex_shader;
            case FRAGMENT -> shaderc_fragment_shader;
            default -> shaderc_geometry_shader;
        };
    }

    /** Smaller uniforms take the space of a whole vector, because the next one may have to begin at a multiple of 16. */
    private static final int VECTOR_BYTES = 16, MATRIX_BYTES = 64;

    /** Finds a place for every uniform. Returns the declaration of the block that has them. */
    private String declareUniforms() {
        var block = new StringBuilder("layout(std140,binding=0) uniform Parameters {\n");
        for (var stage : stages) {
            var uniform = UNIFORM.matcher(stage.source);
            while (uniform.find()) {
                String type = uniform.group(1), name = uniform.group(2);
                if (uniformLocations.containsKey(name)) continue;
                if (type.equals("sampler2D")) {
                    uniformLocations.put(name, FIRST_TEXTURE + textureCount++);
                    continue;
                }
                uniformLocations.put(name, uniformBytes);
                block.append("layout(offset=%d) %s %s;\n".formatted(uniformBytes, type, renamed(name)));
                uniformBytes += type.equals("mat4") ? MATRIX_BYTES : VECTOR_BYTES;
            }
        }
        if (uniformBytes == 0) {
            block.append("vec4 unused;\n");
            uniformBytes = VECTOR_BYTES;
        }
        return block.append("};\n").toString();
    }

    /** BTA has a uniform with the name of a function, which only OpenGL allows. */
    private static String renamed(String uniform) {
        return uniform.equals("texture") ? "btaTextureMatrix" : uniform;
    }

    private String translate(String source) {
        source = source.replaceFirst("(?m)^#version[^\\n]*", "")
                .replace("gl_VertexID", "gl_VertexIndex")
                .replace("gl_InstanceID", "gl_InstanceIndex");
        source = UNIFORM.matcher(source).replaceAll(uniform -> {
            if (!uniform.group(1).equals("sampler2D")) return "\n";
            int binding = textureBinding(uniform.group(2));
            return "\nlayout(binding=" + binding + ") uniform sampler2D " + uniform.group(2) + ";";
        });
        // Every "texture" that has no parenthesis behind it is the uniform and not the function.
        source = source.replaceAll("\\btexture\\b(?!\\s*\\()", renamed("texture"));
        for (int i = 0; i < BLOCKS.length; i++) {
            String declaration = "layout (std140) uniform " + BLOCKS[i];
            if (!source.contains(declaration)) continue;
            usesBlock[i] = true;
            int binding = ShaderBindings.BLOCKS + i;
            source = source.replace(declaration, "layout(std140,binding=" + binding + ") uniform " + BLOCKS[i]);
        }
        return source;
    }

    /** Where shaders find the texture with this name. */
    int textureBinding(String uniform) {
        return ShaderBindings.TEXTURES + uniformLocations.get(uniform) - FIRST_TEXTURE;
    }

    /**
     * Gives a variable the same number in both stages, as Vulkan does not go by its name. A program with three stages
     * already has numbers.
     */
    private String numberVaryings(String source, int stage, Map<String, Integer> numbers) {
        if (stages.size() != 2) return source;
        String direction = stage == VERTEX ? "out" : "in";
        return VARYING.matcher(source).replaceAll(varying -> {
            if (!varying.group(1).equals(direction)) return varying.group();
            int number = numbers.computeIfAbsent(varying.group(3), name -> numbers.size());
            return "layout(location=" + number + ") " + varying.group();
        });
    }

    private void findInputs(String source) {
        var input = INPUT.matcher(source);
        while (input.find()) {
            int location = Integer.parseInt(input.group(1));
            vertexLocations |= 1 << location;
            String declaration = input.group(2) + " " + input.group(3);
            if (declaration.equals("vec4 aColor")) colourLocation = location;
            if (declaration.equals("vec2 aUV")) textureLocation = location;
        }
        if (readsTerrainVertices) name = "terrain";
        else if (source.contains("aConfig")) name = "font";
        else if (source.contains("abone")) name = "entity";
        else if (source.contains("aScale")) name = "particle";
        else name = "other";
    }

    /** Whether a vertex stage still has inputs besides what it reads from a buffer. */
    static boolean hasInputs(String source) {
        return INPUT.matcher(source).find();
    }

    private void recognizeFragmentStage(String source) {
        String digest = ShaderSources.digest(source);
        isLastPass = digest.equals(LAST_PASS);
        isWorldPass = digest.equals(WORLD_PASS);
        alphaParts = GammaCurve.alphaParts(digest);
    }

    private static final Pattern MAIN = Pattern.compile("void\\s+main\\s*\\(\\s*\\)");

    /** Lets a fragment stage draw to the window, and do what BTA's passes over the picture do if they are left out. */
    private static String withPassesOfBta(String source) {
        source = ShaderFiles.read("screen.glsl")
                + source.replace(
                        "gl_FragCoord.xy",
                        "vec2(gl_FragCoord.x,btaHeight>0.0?btaHeight-gl_FragCoord.y:gl_FragCoord.y)");
        if (!source.contains("out vec4 FragColor;")) return source;
        return MAIN.matcher(source).replaceFirst("void btaMain()")
                + ShaderFiles.read("passes.glsl")
                + "void main() { btaMain(); btaFinish(); }";
    }

    /** All of BTA's terrain attributes. */
    private static final Pattern TERRAIN_INPUTS = Pattern.compile("(?m)^layout \\(location = [0-4]\\) in [^;]+;");

    /**
     * BTA's terrain vertices have floats at offsets that Vulkan does not allow. So the shader gets the four words after
     * the position as integers, and puts the floats together again. From the lowest byte to the highest, the words are
     *
     * <pre>
     * attributes.x: red, green, blue, normal x
     * attributes.y: normal y, normal z, lower half of u
     * attributes.z: upper half of u, lower half of v
     * attributes.w: upper half of v, first and second part of aLightShade
     * </pre>
     *
     * <p>So {@code y >> 16} is the lower half of u, and {@code z << 16} moves the upper half above it.
     */
    private static String unpackTerrainInputs(String source) {
        return TERRAIN_INPUTS.matcher(source).replaceAll("").replace("void main() {", """
            layout(location=0) in vec3 aPos;
            layout(location=1) in uvec4 attributes;
            void main() {
                vec3 aColor=vec3(uvec3(attributes.x,attributes.x>>8,attributes.x>>16)&255u)/255.0;
                uint normal=(attributes.x>>24)|(attributes.y<<8);
                vec3 aNormal=unpackSnorm4x8(normal).xyz;
                vec2 aUV=uintBitsToFloat((attributes.yz>>16)|(attributes.zw<<16));
                vec2 aLightShade=vec2((attributes.w>>16)&255u,attributes.w>>24);
            """);
    }

    // ---- Everything else.

    /** The fragment stage for {@link GammaCurve#READ}, which few draws need. */
    long readingModule(MemoryStack stack) {
        if (readingModule == 0) {
            readingModule = ShaderCache.module(
                    stack, GammaCurve.withPixelBelow(fragmentSource), shaderc_fragment_shader, "reading");
        }
        return readingModule;
    }

    boolean isWorldPass() {
        return isWorldPass;
    }

    boolean isLastPass() {
        return isLastPass;
    }

    /** Whether this is the program of BTA's last pass, and not one from a texture pack or mod. */
    public static boolean isLastPassOfBta(int program) {
        var found = OpenGlState.programs.get(program);
        return found != null && found.isLastPass;
    }

    /** The same for its pass over the world. */
    public static boolean isWorldPassOfBta(int program) {
        var found = OpenGlState.programs.get(program);
        return found != null && found.isWorldPass;
    }

    private static final long HASH_START = 0xcbf29ce484222325L, HASH_PRIME = 0x100000001b3L;

    /**
     * <a href="https://en.wikipedia.org/wiki/Fowler%E2%80%93Noll%E2%80%93Vo_hash_function">FNV-1a</a>, with chars in the
     * place of bytes. A String's own hash has too few bits to rely on.
     */
    static long hash(String text) {
        long hash = HASH_START;
        for (int i = 0; i < text.length(); i++) hash = (hash ^ text.charAt(i)) * HASH_PRIME;
        return hash;
    }

    void release() {
        if (terrainReplacement != null) terrainReplacement.release();
        if (postReplacement != null) postReplacement.program().release();
        for (long module : modules) release(module);
        release(packetModule);
        release(readingModule);
    }

    private static void release(long module) {
        if (module != 0) vkDestroyShaderModule(gpu.device, module, null);
    }
}
