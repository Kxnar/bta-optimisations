package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlOnVulkan.*;

import dev.kxnar.bta.mesh.RendererChoice;
import java.util.Map;
import java.util.TreeMap;

/**
 * BTA's gamma as the last step of every shader that draws to the window, in
 * place of a pass over the finished image. The window then holds colours that
 * have been through the curve. A draw that replaces pixels only has to put its
 * own colour through it. One that blends reads the pixel below, takes it back
 * through the curve and blends in the shader. That needs draws whose own faces
 * do not overlap, and few of them. Any other frame uses BTA's pass.
 */
public final class GammaCurve {
    private GammaCurve() {}

    static final int NONE = 0, PLAIN = 1, READ = 2;
    /** VK_IMAGE_LAYOUT_RENDERING_LOCAL_READ_KHR */
    static final int LAYOUT = 1000232000;

    static final String EXTENSION = "VK_KHR_dynamic_rendering_local_read";
    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.curve");
    /** Frames that go on with BTA's pass after one that did not suit this. */
    private static final int PAUSE = 200, MOST = Integer.getInteger("btaopt.curve.most", 40);

    /** The window's images can be made to be read while they are drawn to, there is a use for that, and they are. */
    static boolean able, wanted, readable;

    static boolean active;
    static float power = 1;
    /** Changes with the power. */
    static int version;

    static int reads;
    private static int pause;
    private static boolean apart;
    static long frames, passes, read;
    private static String why;

    /** @return false if this frame needs BTA's pass */
    public static boolean begin(float gamma, boolean suits) {
        active = false;
        if (OFF || !able || !(gamma >= 0 && gamma <= 1)) return false;
        wanted = true;
        if (!readable) return false;
        if (VulkanDevice.PROFILE && FrameStats.without("curve")) return false;
        if (!suits || pause > 0) {
            pause--;
            passes++;
            return false;
        }
        // Make sure that this frame has an image of the window.
        var image = OpenGlOnVulkan.target(0).rgba;
        if (image == null || !image.surface) return false;
        if (gpuDraws(image)) VulkanDevice.gpu.endPass();
        float p = 1.5f - gamma;
        if (p != power) {
            power = p;
            version++;
        }
        reads = 0;
        apart = false;
        frames++;
        return active = true;
    }

    private static boolean gpuDraws(VulkanTexture image) {
        return VulkanDevice.gpu.rendering && VulkanDevice.gpu.color == image;
    }

    public static void end() {
        active = false;
        apart = false;
    }

    /** The faces of each of the following draws do not cover each other, or only where nobody can tell. */
    public static void apart(boolean value) {
        apart = value;
    }

    /** Something that only blends properly one face after the other. This frame shows it slightly off. */
    public static void overlap(String what) {
        if (!active) return;
        if (VulkanDevice.PROFILE || RendererChoice.AUDIT)
            if (!what.equals(why)) System.out.println("CURVE pause: " + (why = what));
        pause = PAUSE;
    }

    static void read(ShaderProgram program, boolean several) {
        read++;
        if (VulkanDevice.PROFILE && LIST) {
            var texture = program.locations.containsKey("colortex") ? image(program, "colortex") : null;
            String key = program.name + " " + program.alpha + " src=" + src + " dst=" + dst + " several=" + several
                    + " apart=" + apart
                    + (texture == null
                            ? ""
                            : " " + texture.w + "x" + texture.h + " binary="
                                    + (texture.cover != null && texture.cover.binary) + " min=" + texture.min);
            if (seen.merge(key, 1, Integer::sum) % 1000 == 1)
                System.out.println("CURVE read " + key + " n=" + seen.get(key) + " frame=" + frames);
        }
        if (++reads > MOST) overlap("many");
        // Glyphs stand side by side, and with this depth test only the face in front counts.
        if (several && !apart && !program.name.equals("font") && !(test && compare == 514)) overlap(program.name);
    }

    // The parts of an atlas that these faces show.
    private static boolean binary(ShaderProgram program, VulkanTexture texture, Mesh mesh, int start, int count) {
        if (program.place < 0 || count > MANY) return false;
        var attribute = mesh.input[program.place];
        if (!attribute.enabled
                || attribute.type != 5126
                || attribute.width != 2
                || attribute.divisor != 0
                || attribute.buffer.shadow == null) return false;
        var bytes = attribute.buffer.shadow;
        int face = count % 6 == 0 ? 6 : count;
        for (int at = attribute.offset + start * attribute.stride, end = at + count * attribute.stride; at < end; ) {
            float u0 = 2, v0 = 2, u1 = -1, v1 = -1;
            for (int i = 0; i < face; i++, at += attribute.stride) {
                float u = bytes.getFloat(at), v = bytes.getFloat(at + 4);
                u0 = Math.min(u0, u);
                u1 = Math.max(u1, u);
                v0 = Math.min(v0, v);
                v1 = Math.max(v1, v);
            }
            if (!texture.cover.binary(u0, v0, u1, v1)) return false;
        }
        return true;
    }

    /** How many vertices of a draw to take at a time, so that each face finds the one below it. */
    static int step(ShaderProgram program, Mesh mesh, int start, int count) {
        return apart || count <= 6 || count > FEW || count % 6 != 0 || sharp(program, mesh, start, count, 1)
                ? count
                : 6;
    }

    private static final int MANY = 600, FEW = 36;
    private static final boolean LIST = Boolean.getBoolean("btaopt.curve.list");
    private static final TreeMap<String, Integer> seen = new TreeMap<>();

    /** What BTA's two passes do to a colour, including that the first one stores bytes. */
    static float map(float c) {
        return (float) Math.pow(Math.round(Math.max(0, Math.min(1, c)) * 255) / 255f, power);
    }

    // What the alpha of BTA's shaders is the product of, besides uColor.
    private static final int VERTEX = 1, IMAGE = 2, LIGHT = 4;
    private static final Map<String, Integer> ALPHA = Map.of(
            "79fc4c0cdfe1bbd5fa6c6aa3a7e22d831f9aec4df36faef6e32fd79afc2b38ca", VERTEX | IMAGE | LIGHT, // world
            "e8b2238c162cb0787ff55abb9d5ca77346b579f0a1909bdc752d81e540e96b00", VERTEX | IMAGE | LIGHT, // font
            "695b5b51646e19c8896b388d7ce9aa2518070a0121bbfdebd3a2701008fecd21", IMAGE | LIGHT, // item
            "bc00253b0ce2522d1e31676257e2de4673a6de0ed374847e58702bbfe8261083", IMAGE | LIGHT, // entity
            "a464fa7ae11c6957c65ad8cf9241d04e09098a85bedb24e3144e25645d460985", IMAGE | LIGHT, // particle
            "879f829afeab6a8949be86ee7751ca63abc94bafd62c9192d38f4c3c9eddb410", VERTEX | LIGHT, // color_world
            "ddd0c677b6f0473d4c37b1100b12b439040c9377f00f22995657312c4d79221d", VERTEX | IMAGE, // interface
            "89182b3d6b7cb94eeb50b51659946f0888a17b439ab544d5805f8b07b9941784", VERTEX, // color
            "33dac12f6afac842ff86d9c6d85af7592e213da3c07452f6fcfc82d2d87bdb69", VERTEX); // lines
    /** @return what {@link #sharp} needs to know, or -1 */
    static int alpha(String fragment) {
        return ALPHA.getOrDefault(TerrainShaders.digest(fragment), -1);
    }

    static VulkanTexture image(ShaderProgram program, String name) {
        return images.get(textures[program.units[program.locations.get(name) - 4096]]);
    }

    /** Every pixel of this draw either replaces what is there or leaves it alone. */
    static boolean sharp(ShaderProgram program, Mesh mesh, int start, int count, int instances) {
        if (program.alpha < 0 || mesh == null || src != 770 || dst != 771) return false;
        if (program.data.getFloat(program.locations.get("uColor") + 12) != 1) return false;
        if ((program.alpha & LIGHT) != 0 && program.data.getFloat(program.locations.get("uLightMapStrength")) != 0) {
            var light = image(program, "lighttex");
            if (light != null && (light.cover == null || !light.cover.solid)) return false;
        }
        if ((program.alpha & IMAGE) != 0) {
            var texture = image(program, "colortex");
            if (texture != null
                    && !(texture.cover != null
                            && texture.exact()
                            && (texture.cover.binary
                                    || instances == 1 && binary(program, texture, mesh, start, count)))) return false;
        }
        if ((program.alpha & VERTEX) == 0) return true;
        if (program.colour < 0) return false;
        var attribute = mesh.input[program.colour];
        if (!attribute.enabled) return constants[program.colour][3] == 1;
        var bytes = attribute.buffer.shadow;
        if (attribute.width != 4 || attribute.type != 5121 || !attribute.normalized || bytes == null) return false;
        int n = attribute.divisor == 0 ? count : instances,
                at = attribute.offset + 3 + (attribute.divisor == 0 ? start * attribute.stride : 0);
        for (int i = 0; i < n; i++, at += attribute.stride) if (bytes.get(at) != -1) return false;
        return true;
    }

    /** Goes after the declaration of FragColor. */
    static final String CODE = """

        layout(constant_id=1) const int btaCurve=0;
        #ifdef BTA_READ
        layout(input_attachment_index=0,binding=14) uniform subpassInput btaUnder;
        layout(constant_id=2) const int btaSource=1;
        layout(constant_id=3) const int btaTarget=0;
        layout(constant_id=4) const int btaSkip=0;
        vec4 btaFactor(int f,vec4 s,vec4 d) {
            switch (f) {
                case 0: return vec4(0.0);
                case 768: return s;
                case 769: return 1.0-s;
                case 770: return vec4(s.a);
                case 771: return vec4(1.0-s.a);
                case 772: return vec4(d.a);
                case 773: return vec4(1.0-d.a);
                case 774: return d;
                case 775: return 1.0-d;
                case 776: return vec4(vec3(min(s.a,1.0-d.a)),1.0);
                default: return vec4(1.0);
            }
        }
        #endif
        // The first pass would have stored bytes.
        vec3 btaBytes(vec3 c) { return floor(clamp(c,0.0,1.0)*255.0+0.5)*(1.0/255.0); }
        void btaFinish() {
            if (btaCurve==0) return;
        #ifdef BTA_READ
            vec4 s=clamp(FragColor,0.0,1.0),d=subpassLoad(btaUnder);
            // It would only put back what an earlier face of this draw has covered.
            if (btaSkip!=0 && s.a==0.0) discard;
            d.rgb=btaBytes(pow(d.rgb,vec3(btaPower.y)));
            FragColor=s*btaFactor(btaSource,s,d)+d*btaFactor(btaTarget,s,d);
        #endif
            FragColor.rgb=pow(btaBytes(FragColor.rgb),vec3(btaPower.x));
        }
        """;
    /** Members of the push constants, after the first one of four bytes. */
    static final String CONSTANTS = "layout(offset=8) vec2 btaPower; layout(offset=16) vec4 btaGrade[3];";

    /** The variant of a fragment stage that blends on its own. */
    static String reading(String source) {
        return source.replaceFirst("#version 450\n", "#version 450\n#define BTA_READ\n");
    }
}
