package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.DrawCalls.VERTICES_PER_FACE;
import static dev.kxnar.bta.vulkan.OpenGlState.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.PROFILE;
import static org.lwjgl.opengl.GL11.*;

import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.texture.ShaderSources;
import java.util.Map;

/**
 * Does BTA's gamma in every shader that draws to the window, in place of a pass over the finished picture. Only with
 * colours=fast.
 *
 * <p>The window then holds colours after the curve. A draw that replaces pixels only has to put its own colour through
 * it, in passes.glsl. One that blends has to read the pixel below, take it back through the curve and blend in the
 * shader. That only works for draws whose own faces do not overlap, and costs time, so there must be few of them. A
 * frame that does not suit uses BTA's pass, and so do the frames after it for a while.
 */
public final class GammaCurve {
    private GammaCurve() {}

    /** What a shader does: nothing, put its colour through the curve, or blend with the pixel below as well. */
    static final int NONE = 0, PLAIN = 1, READ = 2;

    static final String EXTENSION = "VK_KHR_dynamic_rendering_local_read";
    // LWJGL's bindings are older than these.
    /** VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_LOCAL_READ_FEATURES_KHR */
    static final int FEATURE_TYPE = 1000232000;
    /** VK_IMAGE_LAYOUT_RENDERING_LOCAL_READ_KHR */
    static final int LAYOUT = 1000232000;

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.curve");
    /** How many frames use BTA's pass after one that did not suit. */
    private static final int PAUSE_FRAMES = 200;
    /** Draws in a frame that may read the pixel below. */
    private static final int MAX_READS = 40;

    /** Whether shaders could read the window's images while they draw to them. */
    static boolean canBeReadable;
    /** Whether that would be of use, and whether the current images were made for it. */
    static boolean shouldBeReadable, isReadable;

    static boolean active;
    static float power = 1;
    /** Changes with the power. */
    static int version;

    private static int readsThisFrame, pauseFramesLeft;
    private static boolean facesAreApart;
    private static String lastReason;

    /**
     * Before anything is drawn.
     * @param suits whether the game expects few translucent faces
     * @return false if this frame needs BTA's pass
     */
    public static boolean begin(float gamma, boolean suits) {
        active = false;
        if (OFF || !canBeReadable || !(gamma >= 0 && gamma <= 1)) return false;
        shouldBeReadable = true;
        if (!isReadable) return false;
        if (!suits || pauseFramesLeft > 0) {
            pauseFramesLeft--;
            return false;
        }
        var window = VulkanWindow.target();
        if (!window.isWindow()) return false;
        // The image needs another layout for this.
        if (RenderPasses.drawsTo(window.color)) RenderPasses.end();
        float newPower = 1.5f - gamma;
        if (newPower != power) {
            power = newPower;
            version++;
        }
        readsThisFrame = 0;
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

    /** Says that the faces of each of the following draws do not cover each other, or only where nobody can tell. */
    public static void setFacesApart(boolean value) {
        facesAreApart = value;
    }

    /** Goes back to BTA's pass from the next frame on. Whatever this frame cannot do right shows slightly wrong once. */
    public static void pauseBecause(String reason) {
        if (!active) return;
        pauseFramesLeft = PAUSE_FRAMES;
        if ((PROFILE || Audit.ON) && !reason.equals(lastReason)) {
            System.out.println("Gamma goes back to BTA's pass for a while: " + reason);
            lastReason = reason;
        }
    }

    /** Has to be called for every draw that reads what is below it. */
    static void countRead(ShaderProgram program, boolean severalFaces) {
        if (++readsThisFrame > MAX_READS) pauseBecause("many translucent draws");
        boolean onlyFrontFaceCounts = depthTest && depthFunction == GL_EQUAL;
        boolean areGlyphsSideBySide = program.name.equals("font");
        if (severalFaces && !facesAreApart && !areGlyphsSideBySide && !onlyFrontFaceCounts) pauseBecause(program.name);
    }

    /** Draws with more vertices are not taken apart by {@link #verticesPerDraw}. */
    private static final int MAX_SPLIT_VERTICES = 36;

    /** Takes small draws apart into single faces, so that each face finds the one below it already drawn. */
    static int verticesPerDraw(ShaderProgram program, VertexArray array, int first, int vertices) {
        boolean hasFewFaces =
                vertices > VERTICES_PER_FACE && vertices <= MAX_SPLIT_VERTICES && vertices % VERTICES_PER_FACE == 0;
        boolean isSplit = hasFewFaces && !facesAreApart && !replacesPixels(program, array, first, vertices, 1);
        return isSplit ? VERTICES_PER_FACE : vertices;
    }

    /** What BTA's two passes do to a colour. The first one stores bytes. */
    static float apply(float channel) {
        return (float) Math.pow(Math.round(Math.max(0, Math.min(1, channel)) * 255) / 255f, power);
    }

    // ---- Draws that blend, but only with an alpha of 0 or 1.

    /** Bits for what the alpha of a BTA shader is the product of, besides uColor. */
    private static final int VERTEX = 1, TEXTURE = 2, LIGHT = 4;

    /**
     * The digest of a fragment stage by {@link ShaderSources#digest}, and the parts of its alpha.
     *
     * <p>Yes, this recognises shaders by their fucking SHA-256. One that is not in here, such as a texture pack's, is
     * still drawn correctly, but only by blending in the shader.
     */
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
                boolean isBinary = texture.opacity.isBinary
                        || instances == 1 && showsBinaryParts(program, texture, array, first, vertices);
                if (!isBinary) return false;
            }
        }
        return (program.alphaParts & VERTEX) == 0 || verticesAreSolid(program, array, first, vertices, instances);
    }

    private static float uniform(ShaderProgram program, String name, int component) {
        return program.uniforms.getFloat(program.uniformLocations.get(name) + component * Float.BYTES);
    }

    /** Reading the vertices of a larger draw would take longer than {@link #showsBinaryParts} can save. */
    private static final int MAX_CHECKED_VERTICES = 600;

    /** Whether the parts of an atlas that these faces show have no alpha between 0 and 1. */
    private static boolean showsBinaryParts(
            ShaderProgram program, VulkanTexture texture, VertexArray array, int first, int vertices) {
        if (program.textureLocation < 0 || vertices > MAX_CHECKED_VERTICES) return false;
        var uv = array.attributes[program.textureLocation];
        if (!uv.enabled || uv.type != GL_FLOAT || uv.width != 2 || uv.divisor != 0) return false;
        var bytes = uv.buffer.contents;
        if (bytes == null) return false;
        int faceVertices = vertices % VERTICES_PER_FACE == 0 ? VERTICES_PER_FACE : vertices;
        for (int from = first; from < first + vertices; from += faceVertices) {
            float minU = 1, minV = 1, maxU = 0, maxV = 0;
            for (int i = from; i < from + faceVertices; i++) {
                int offset = uv.offset + i * uv.stride;
                float u = bytes.getFloat(offset), v = bytes.getFloat(offset + Float.BYTES);
                minU = Math.min(minU, u);
                maxU = Math.max(maxU, u);
                minV = Math.min(minV, v);
                maxV = Math.max(maxV, v);
            }
            if (!texture.opacity.isBinaryIn(minU, minV, maxU, maxV)) return false;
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
        boolean isPerVertex = colour.divisor == 0;
        int from = isPerVertex ? first : 0, count = isPerVertex ? vertices : instances;
        for (int i = from; i < from + count; i++) {
            int alpha = bytes.get(colour.offset + i * colour.stride + 3) & 255;
            if (alpha != 255) return false;
        }
        return true;
    }

    /** The variant of a fragment stage for {@link #READ}. */
    static String withPixelBelow(String source) {
        return source.replaceFirst("#version 450\n", "#version 450\n#define BTA_READ\n");
    }
}
