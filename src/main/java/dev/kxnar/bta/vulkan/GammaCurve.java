package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlState.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.PROFILE;
import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;
import static org.lwjgl.opengl.GL11.*;

import dev.kxnar.bta.mesh.RendererChoice;
import java.util.Map;

/**
 * Does BTA's gamma in every shader that draws to the window, in place of a pass over the finished picture. Only with
 * colours=fast.
 *
 * <p>The window then holds colours after the curve. A draw that replaces pixels only has to put its own colour through
 * it. One that blends has to read the pixel below, take it back through the curve and blend in the shader. That only
 * works for draws whose own faces do not overlap, and costs time, so there must be few of them. A frame that does not
 * suit uses BTA's pass, and so do the frames after it for a while.
 */
public final class GammaCurve {
    private GammaCurve() {}

    /** What a shader does: nothing, put its colour through the curve, or blend with the pixel below as well. */
    static final int NONE = 0, PLAIN = 1, READ = 2;

    static final String EXTENSION = "VK_KHR_dynamic_rendering_local_read";
    /** VK_IMAGE_LAYOUT_RENDERING_LOCAL_READ_KHR, which is newer than LWJGL's bindings. */
    static final int LAYOUT = 1000232000;

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.curve");
    /** How many frames use BTA's pass after one that did not suit. */
    private static final int PAUSE = 200;
    /** Draws in a frame that may read the pixel below. */
    private static final int MOST_READS = 40;

    /** Whether the window's images could be read while they are drawn to, whether that is of use, and whether they are. */
    static boolean able, wanted, readable;

    static boolean active;
    static float power = 1;
    /** Changes with the power. */
    static int version;

    private static int reads, pause;
    private static boolean facesAreApart;
    private static String lastReason;

    /**
     * Before anything is drawn.
     * @param suits whether the game expects few translucent faces
     * @return false if this frame needs BTA's pass
     */
    public static boolean begin(float gamma, boolean suits) {
        active = false;
        if (OFF || !able || !(gamma >= 0 && gamma <= 1)) return false;
        wanted = true;
        if (!readable) return false;
        if (!suits || pause > 0) {
            pause--;
            return false;
        }
        var window = VulkanWindow.target();
        if (!window.isWindow()) return false;
        // The image needs another layout for this.
        if (gpu.rendering && gpu.color == window.color) gpu.endPass();
        float next = 1.5f - gamma;
        if (next != power) {
            power = next;
            version++;
        }
        reads = 0;
        facesAreApart = false;
        active = true;
        return true;
    }

    public static void end() {
        active = false;
        facesAreApart = false;
    }

    static boolean appliesTo(RenderTarget target) {
        return active && target.isWindow();
    }

    /** The faces of each of the following draws do not cover each other, or only where nobody can tell. */
    public static void apart(boolean value) {
        facesAreApart = value;
    }

    /** This frame has something that needs one face to be done before the next. It shows slightly wrong once. */
    public static void overlap(String reason) {
        if (!active) return;
        pause = PAUSE;
        if ((PROFILE || RendererChoice.AUDIT) && !reason.equals(lastReason)) {
            System.out.println("Gamma goes back to BTA's pass for a while: " + reason);
            lastReason = reason;
        }
    }

    /** A draw reads what is below it. */
    static void read(ShaderProgram program, boolean severalFaces) {
        if (++reads > MOST_READS) overlap("many translucent draws");
        boolean onlyFrontFaceCounts = depthTest && depthFunction == GL_EQUAL;
        // Glyphs stand side by side.
        boolean apart = facesAreApart || program.name.equals("font") || onlyFrontFaceCounts;
        if (severalFaces && !apart) overlap(program.name);
    }

    /** Vertices of a face, and of the largest draw that {@link #step} takes apart. */
    private static final int FACE = 6, FEW = 36;

    /** How many vertices of a draw to take at a time, so that each face finds the one below it. */
    static int step(ShaderProgram program, VertexArray array, int first, int vertices) {
        boolean splits = !facesAreApart && vertices > FACE && vertices <= FEW && vertices % FACE == 0;
        return splits && !replacesPixels(program, array, first, vertices, 1) ? FACE : vertices;
    }

    /** What BTA's two passes do to a colour. The first one stores bytes. */
    static float map(float channel) {
        return (float) Math.pow(Math.round(Math.max(0, Math.min(1, channel)) * 255) / 255f, power);
    }

    // ---- Draws that blend, but only with an alpha of 0 or 1.

    // What the alpha of a BTA shader is the product of, besides uColor.
    private static final int VERTEX = 1, TEXTURE = 2, LIGHT = 4;

    /** By {@link TerrainShaders#digest} of the fragment stage. */
    private static final Map<String, Integer> ALPHA_PARTS = Map.of(
            "79fc4c0cdfe1bbd5fa6c6aa3a7e22d831f9aec4df36faef6e32fd79afc2b38ca", VERTEX | TEXTURE | LIGHT, // world
            "e8b2238c162cb0787ff55abb9d5ca77346b579f0a1909bdc752d81e540e96b00", VERTEX | TEXTURE | LIGHT, // font
            "695b5b51646e19c8896b388d7ce9aa2518070a0121bbfdebd3a2701008fecd21", TEXTURE | LIGHT, // item
            "bc00253b0ce2522d1e31676257e2de4673a6de0ed374847e58702bbfe8261083", TEXTURE | LIGHT, // entity
            "a464fa7ae11c6957c65ad8cf9241d04e09098a85bedb24e3144e25645d460985", TEXTURE | LIGHT, // particle
            "879f829afeab6a8949be86ee7751ca63abc94bafd62c9192d38f4c3c9eddb410", VERTEX | LIGHT, // color_world
            "ddd0c677b6f0473d4c37b1100b12b439040c9377f00f22995657312c4d79221d", VERTEX | TEXTURE, // interface
            "89182b3d6b7cb94eeb50b51659946f0888a17b439ab544d5805f8b07b9941784", VERTEX, // color
            "33dac12f6afac842ff86d9c6d85af7592e213da3c07452f6fcfc82d2d87bdb69", VERTEX); // lines

    /** What {@link #replacesPixels} needs to know about a program, or -1 if it is not one of BTA's. */
    static int alphaParts(String digest) {
        return ALPHA_PARTS.getOrDefault(digest, -1);
    }

    /** The texture that a program uses under this name, or null. */
    static VulkanTexture texture(ShaderProgram program, String uniform) {
        int number = program.uniformLocations.get(uniform) - ShaderProgram.FIRST_TEXTURE;
        return textureOfUnit(program.textureUnits[number]);
    }

    /** Whether every pixel of a draw that blends either replaces what is there or leaves it alone. */
    static boolean replacesPixels(ShaderProgram program, VertexArray array, int first, int vertices, int instances) {
        if (program.alphaParts < 0 || array == null) return false;
        if (blendSource != GL_SRC_ALPHA || blendDestination != GL_ONE_MINUS_SRC_ALPHA) return false;
        if (uniform(program, "uColor", 3) != 1) return false;
        if ((program.alphaParts & LIGHT) != 0 && uniform(program, "uLightMapStrength", 0) != 0) {
            var light = texture(program, "lighttex");
            if (light != null && (light.opacity == null || !light.opacity.isSolid)) return false;
        }
        if ((program.alphaParts & TEXTURE) != 0) {
            var texture = texture(program, "colortex");
            if (texture != null) {
                if (texture.opacity == null || !texture.isSampledExactly()) return false;
                boolean binary = texture.opacity.isBinary
                        || instances == 1 && showsBinaryParts(program, texture, array, first, vertices);
                if (!binary) return false;
            }
        }
        return (program.alphaParts & VERTEX) == 0 || verticesAreSolid(program, array, first, vertices, instances);
    }

    private static float uniform(ShaderProgram program, String name, int component) {
        return program.uniforms.getFloat(program.uniformLocations.get(name) + component * Float.BYTES);
    }

    /** Vertices that {@link #showsBinaryParts} looks at. */
    private static final int MANY = 600;

    /** Whether the parts of an atlas that these faces show have no alpha between 0 and 1. */
    private static boolean showsBinaryParts(
            ShaderProgram program, VulkanTexture texture, VertexArray array, int first, int vertices) {
        if (program.textureLocation < 0 || vertices > MANY) return false;
        var uv = array.attributes[program.textureLocation];
        if (!uv.enabled || uv.type != GL_FLOAT || uv.width != 2 || uv.divisor != 0) return false;
        var bytes = uv.buffer.contents;
        if (bytes == null) return false;
        int face = vertices % FACE == 0 ? FACE : vertices;
        for (int from = first; from < first + vertices; from += face) {
            float u0 = 1, v0 = 1, u1 = 0, v1 = 0;
            for (int i = from; i < from + face; i++) {
                int at = uv.offset + i * uv.stride;
                float u = bytes.getFloat(at), v = bytes.getFloat(at + Float.BYTES);
                u0 = Math.min(u0, u);
                u1 = Math.max(u1, u);
                v0 = Math.min(v0, v);
                v1 = Math.max(v1, v);
            }
            if (!texture.opacity.isBinaryIn(u0, v0, u1, v1)) return false;
        }
        return true;
    }

    private static boolean verticesAreSolid(
            ShaderProgram program, VertexArray array, int first, int vertices, int instances) {
        if (program.colourLocation < 0) return false;
        var colour = array.attributes[program.colourLocation];
        if (!colour.enabled) return attributeValues[program.colourLocation][3] == 1;
        var bytes = colour.buffer.contents;
        if (colour.width != 4 || colour.type != GL_UNSIGNED_BYTE || !colour.normalized || bytes == null) return false;
        boolean perVertex = colour.divisor == 0;
        int from = perVertex ? first : 0, count = perVertex ? vertices : instances;
        for (int i = from; i < from + count; i++) {
            int alpha = bytes.get(colour.offset + i * colour.stride + 3) & 255;
            if (alpha != 255) return false;
        }
        return true;
    }

    // ---- For the fragment shaders.

    /** Members of the push constants, see {@link ShaderBindings}. */
    static final String CONSTANTS = "layout(offset=8) vec2 btaPower; layout(offset=16) vec4 btaGrade[3];";

    /** Goes after the declaration of FragColor. The shader has to call btaFinish() last. */
    static final String CODE = """

        layout(constant_id=1) const int btaCurve=0;
        #ifdef BTA_READ
        layout(input_attachment_index=0,binding=14) uniform subpassInput btaUnder;
        layout(constant_id=2) const int btaSource=1;
        layout(constant_id=3) const int btaTarget=0;
        layout(constant_id=4) const int btaSkip=0;
        // OpenGL's blend factors.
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
        // BTA's first pass would have stored bytes.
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

    /** The variant of a fragment stage for {@link #READ}. */
    static String reading(String source) {
        return source.replaceFirst("#version 450\n", "#version 450\n#define BTA_READ\n");
    }
}
