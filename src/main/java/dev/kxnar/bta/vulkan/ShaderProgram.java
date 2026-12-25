package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.lwjgl.system.MemoryStack;

/** A linked BTA program owns a std140 parameter block and immutable SPIR-V stages. */
public final class ShaderProgram {
    static final class Stage {
        final int kind;
        String text;

        Stage(int kind) {
            this.kind = kind;
        }
    }

    static final Pattern UNIFORM = Pattern.compile("(?m)^\\s*uniform\\s+(\\w+)\\s+(\\w+)\\s*;");
    static final Pattern INPUT = Pattern.compile("layout\\s*\\(location\\s*=\\s*(\\d+)\\)\\s+in\\s+\\w+\\s+\\w+");
    private static final Pattern COLOUR =
            Pattern.compile("layout\\s*\\(location\\s*=\\s*(\\d+)\\)\\s+in\\s+vec4\\s+aColor;");
    private static final Pattern PLACE =
            Pattern.compile("layout\\s*\\(location\\s*=\\s*(\\d+)\\)\\s+in\\s+vec2\\s+aUV;");
    /** Digests of BTA's own fragment shaders. */
    private static final String GAMMA_PASS = "cea39ca3fa23f91b5abd3ac14fa6ce4a3dc05895eb0f3ed5cc28c7583b6d0959",
            COLOUR_PASS = "b11307753918356349a748cb44c067db13230847efeabf7e2ef8a35fd7d8e967";

    static final String[] BLOCKS = {"Matrices", "FogState", "Bones"};
    static long compiler, options;
    final ArrayList<Stage> stages = new ArrayList<>();
    final long[] modules = new long[3];
    /** The vertex stage that reads terrain packets, in programs with terrain vertices. */
    long pulled;

    /** Whether this is BTA's own last pass, or its pass that corrects the colours of the world. */
    boolean gammaPass, colourPass;

    /** The fragment stage, and the variant for {@link GammaCurve#READ}. */
    String pixels;

    private long reading;

    long reading(MemoryStack stack) {
        if (reading == 0)
            reading = ShaderCache.module(stack, GammaCurve.reading(pixels), shaderc_fragment_shader, "reading");
        return reading;
    }
    /** Where the vertices have their colour, or -1. */
    int colour = -1;
    /** Where they have their texture coordinates, or -1. */
    int place = -1;
    /** See {@link GammaCurve#alpha}. */
    int alpha = -1;
    /** A quicker pair with the same result, for BTA's own terrain shader. */
    ShaderProgram ground;

    MaterialUniforms material;
    DrawPipelines.Variant variants;
    final int[] bindings = new int[3];
    final boolean[] blocks = new boolean[3];
    final int[] units;
    final HashMap<String, Integer> locations = new HashMap<>();
    final ByteBuffer data = ByteBuffer.allocate(2048).order(ByteOrder.nativeOrder());
    int bytes, samplers, attributes, modelAt, zAt;
    // The mapped ring can be write-combined. Compare against a CPU copy,
    // never read it back from the GPU allocation. Compare raw bits, including
    // padding, signed zeros and NaNs. Offsets expire at every submission.
    private final byte[] previous = new byte[data.capacity()];
    private long uploaded = -1;
    boolean dirty;

    int parameters() {
        if (uploaded != gpu.sent || dirty && !Arrays.equals(previous, 0, bytes, data.array(), 0, bytes)) {
            parameterOffset = gpu.reserve(bytes, gpu.alignment);
            gpu.slot.arena.mapped.put(parameterOffset, data, 0, bytes);
            System.arraycopy(data.array(), 0, previous, 0, bytes);
            uploaded = gpu.sent;
        }
        dirty = false;
        return parameterOffset;
    }

    int parameterOffset;
    boolean terrain, vertexIdentity;
    String name = "";
    /** From all of the source, or 0. See {@link PipelineHistory}. */
    long identity;

    ShaderProgram() {
        this(new int[8]);
    }

    ShaderProgram(int[] units) {
        this.units = units;
    }

    static void init() {
        compiler = shaderc_compiler_initialize();
        options = shaderc_compile_options_initialize();
        need(compiler != 0 && options != 0, "shaderc unavailable");
        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
        shaderc_compile_options_set_auto_map_locations(options, true);
        gpu.cleanup.push(() -> {
            shaderc_compile_options_release(options);
            shaderc_compiler_release(compiler);
        });
    }

    void link() {
        // Assign named varying locations across stages. Some fragment programs
        // consume only a subset of the vertex outputs.
        var varying = new HashMap<String, Integer>();
        Pattern fields = Pattern.compile("(?m)^(in|out) (vec[234]|float|int) (\\w+);");
        StringBuilder header = new StringBuilder("#version 450\nlayout(std140,binding=0) uniform Parameters {\n");
        for (var stage : stages) {
            if (stage.kind == 35633 && stage.text.contains("aLightShade")) terrain = true;
            var m = UNIFORM.matcher(stage.text);
            while (m.find()) {
                String type = m.group(1), key = m.group(2);
                if (locations.containsKey(key)) continue;
                if (type.equals("sampler2D")) {
                    locations.put(key, 4096 + samplers++);
                } else {
                    locations.put(key, bytes);
                    header.append("layout(offset=")
                            .append(bytes)
                            .append(") ")
                            .append(type)
                            .append(' ')
                            .append(key.equals("texture") ? "btaTextureMatrix" : key)
                            .append(";\n");
                    bytes += type.equals("mat4") ? 64 : 16;
                }
            }
        }
        modelAt = locations.getOrDefault("model", -1);
        zAt = locations.getOrDefault("uZ", -1);
        material = new MaterialUniforms(this);
        if (bytes == 0) {
            header.append("vec4 unused;\n");
            bytes = 16;
        }
        header.append("};\n");
        for (var stage : stages) {
            vertexIdentity |= stage.text.contains("gl_Vertex")
                    || stage.text.contains("gl_Primitive")
                    || stage.text.contains("gl_Draw")
                    || stage.text.contains("gl_Base");
            String src = stage.text
                    .replaceFirst("(?m)^#version[^\\n]*", "")
                    .replace("gl_VertexID", "gl_VertexIndex")
                    .replace("gl_InstanceID", "gl_InstanceIndex");
            src = UNIFORM.matcher(src)
                    .replaceAll(match -> match.group(1).equals("sampler2D")
                            ? "\nlayout(binding=" + (locations.get(match.group(2)) - 4096 + 4) + ") uniform sampler2D "
                                    + match.group(2) + ";"
                            : "\n");
            src = src.replaceAll("\\btexture\\b(?!\\s*\\()", "btaTextureMatrix");
            for (int i = 0; i < 3; i++) {
                String tag = "layout (std140) uniform " + BLOCKS[i];
                if (src.contains(tag)) {
                    blocks[i] = true;
                    src = src.replace(tag, "layout(std140,binding=" + (i + 1) + ") uniform " + BLOCKS[i]);
                }
            }
            int slot = switch (stage.kind) {
                case 35633 -> 0;
                case 35632 -> 1;
                case 36313 -> 2;
                default -> throw new IllegalStateException("stage");
            };
            if (Swapchain.DIRECT && slot == 1) {
                src = "layout(push_constant) uniform Screen { float btaHeight; " + GammaCurve.CONSTANTS + " };\n"
                        + src.replace(
                                "gl_FragCoord.xy",
                                "vec2(gl_FragCoord.x,btaHeight>0.0?btaHeight-gl_FragCoord.y:gl_FragCoord.y)");
                if (src.contains("out vec4 FragColor;"))
                    src = src.replaceFirst("void\\s+main\\s*\\(\\s*\\)", "void btaMain()") + GammaCurve.CODE + GRADE;
            }
            String packets = null;
            if (slot == 0) {
                // BTA stores two floats at byte 18. Fetch aligned words and
                // reconstruct them exactly, without requiring unaligned VK input.
                if (src.contains("aLightShade")) {
                    src = src.replaceAll("(?m)^layout \\(location = [1-4]\\) in [^;]+;", "")
                            .replace("void main() {", "layout(location=1) in uvec4 attributes;\nvoid main() {");
                    packets = MeshPacketShader.from(src);
                    src = src.replace("void main() {", "void main() {\n" + RAW);
                }
                var tint = COLOUR.matcher(src);
                if (tint.find()) colour = Integer.parseInt(tint.group(1));
                var uv = PLACE.matcher(src);
                if (uv.find()) place = Integer.parseInt(uv.group(1));
                var in = INPUT.matcher(src);
                while (in.find()) attributes |= 1 << Integer.parseInt(in.group(1));
                name = terrain
                        ? "terrain"
                        : src.contains("aConfig")
                                ? "font"
                                : src.contains("abone") ? "entity" : src.contains("aScale") ? "particle" : "draw";
            }
            if (stages.size() == 2) {
                src = link(src, fields, varying, slot);
                if (packets != null) packets = link(packets, fields, varying, slot);
            }
            try (var stack = MemoryStack.stackPush()) {
                identity = identity * 0x100000001b3L + hash(header + src);
                modules[slot] = ShaderCache.module(
                        stack,
                        header + src,
                        slot == 0
                                ? shaderc_vertex_shader
                                : slot == 1 ? shaderc_fragment_shader : shaderc_geometry_shader,
                        "bta");
                if (slot == 1) {
                    String digest = TerrainShaders.digest(stage.text);
                    gammaPass = digest.equals(GAMMA_PASS);
                    colourPass = digest.equals(COLOUR_PASS);
                    alpha = GammaCurve.alpha(stage.text);
                    if (src.contains("void btaFinish()")) pixels = header + src;
                }
                if (packets != null)
                    pulled = ShaderCache.module(stack, header + packets, shaderc_vertex_shader, "terrain");
            }
        }
        if (pulled != 0)
            try (var stack = MemoryStack.stackPush()) {
                ground = TerrainShaders.link(stack, this);
            }
    }

    public static long hash(String text) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) h = (h ^ text.charAt(i)) * 0x100000001b3L;
        return h;
    }

    private static final String RAW = """
        vec3 aColor=vec3(uvec3(attributes.x,attributes.x>>8,attributes.x>>16)&255u)/255.0;
        uint normal=(attributes.x>>24)|(attributes.y<<8);
        vec3 aNormal=unpackSnorm4x8(normal).xyz;
        vec2 aUV=uintBitsToFloat((attributes.yz>>16)|(attributes.zw<<16));
        vec2 aLightShade=vec2((attributes.w>>16)&255u,attributes.w>>24);
        """;

    // A pipeline sets the mode when it is built. See Grade.
    private static final String GRADE = """

        layout(constant_id=0) const int btaMode=0;
        void main() {
            btaMain();
            if (btaMode!=0) {
                vec4 c=vec4(clamp(FragColor.rgb,0.0,1.0),btaMode==1?1.0:0.0);
                FragColor.rgb=vec3(dot(btaGrade[0],c),dot(btaGrade[1],c),dot(btaGrade[2],c));
            }
            btaFinish();
        }
        """;

    // Give a varying the same location in both stages.
    private static String link(String src, Pattern fields, Map<String, Integer> varying, int slot) {
        return fields.matcher(src).replaceAll(match -> {
            boolean vertexOut = slot == 0 && match.group(1).equals("out");
            boolean fragmentIn = slot == 1 && match.group(1).equals("in");
            if (!vertexOut && !fragmentIn) return match.group();
            int index = varying.computeIfAbsent(match.group(3), key -> varying.size());
            return "layout(location=" + index + ") " + match.group();
        });
    }

    void release() {
        if (ground != null) ground.release();
        if (reading != 0) vkDestroyShaderModule(gpu.dev, reading, null);
        if (pulled != 0) vkDestroyShaderModule(gpu.dev, pulled, null);
        for (long module : modules) if (module != 0) vkDestroyShaderModule(gpu.dev, module, null);
    }
}
