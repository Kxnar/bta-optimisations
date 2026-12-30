package dev.kxnar.bta.vulkan;

import static org.lwjgl.util.shaderc.Shaderc.shaderc_fragment_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_vertex_shader;

import dev.kxnar.bta.texture.ShaderSources;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.core.util.helper.Color;
import org.joml.Matrix3f;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4fc;
import org.lwjgl.system.MemoryStack;

/**
 * Our version of BTA's terrain shader, in terrain.vert and terrain.frag. Its result is the same, but BTA's repeats a lot
 * of work for every vertex and pixel: products of matrices, light, the way back from a pixel to its distance, and
 * textures that most blocks do not have. It never stands in for the shader of a texture pack.
 */
final class TerrainShaders {
    private TerrainShaders() {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.ground");
    /** Digests of the shader of BTA that this stands in for. */
    private static final String VERTEX = "95276fb48a46e0a6217b20b396f77a1291dd4685dc7a9ef452da642709cb5849",
            FRAGMENT = "060f16b14daa23bc4b0aefe7fdd2cd61ca2d814cca75e0a29f342ea74927f4eb";

    /** Of the uniform block in terrain.glsl: a matrix, nine vectors, and one vector per region. */
    private static final int UNIFORM_BYTES = 64 + 9 * 16 + TerrainRegions.MAX_REGIONS * 16;

    /** Our program for this one of the game, or null if that is not the one we know. */
    static ShaderProgram replacementFor(MemoryStack stack, ShaderProgram original) {
        if (OFF || original.stages.size() != 2) return null;
        for (var stage : original.stages) {
            String expected = stage.index() == ShaderProgram.VERTEX ? VERTEX : FRAGMENT;
            if (!ShaderSources.digest(stage.source).equals(expected)) return null;
        }
        var ours = new ShaderProgram(original.textureUnits);
        ours.name = "terrain";
        ours.uniformBytes = UNIFORM_BYTES;
        ours.textureCount = original.textureCount;
        String vertexSource = ShaderFiles.read("terrain.vert");
        ours.fragmentSource = ShaderFiles.read("terrain.frag");
        ours.packetModule = ShaderCache.module(stack, vertexSource, shaderc_vertex_shader, "terrain");
        ours.modules[ShaderProgram.FRAGMENT] =
                ShaderCache.module(stack, ours.fragmentSource, shaderc_fragment_shader, "terrain");
        ours.identity = ShaderProgram.hash(vertexSource + ours.fragmentSource);
        return ours;
    }

    /** The program that tests boxes, see {@link OcclusionTests}. It shares the uniforms of the one above. */
    static ShaderProgram occlusionTest(MemoryStack stack) {
        var program = new ShaderProgram();
        program.name = "occlusion test";
        String vertexSource = ShaderFiles.read("occlusion_test.vert");
        String fragmentSource = ShaderFiles.read("occlusion_test.frag");
        if (VulkanDevice.gpu.canVoteInFragments) fragmentSource = withSubgroupVote(fragmentSource);
        program.modules[ShaderProgram.VERTEX] =
                ShaderCache.module(stack, vertexSource, shaderc_vertex_shader, program.name);
        program.modules[ShaderProgram.FRAGMENT] =
                ShaderCache.module(stack, fragmentSource, shaderc_fragment_shader, program.name);
        program.identity = ShaderProgram.hash(vertexSource + fragmentSource);
        return program;
    }

    static String withSubgroupVote(String source) {
        return source.replace("#version 450", "#version 450\n#define USE_SUBGROUP_VOTE");
    }

    /**
     * Sets the uniforms of our program for the game's current state.
     *
     * @param camera BTA's matrices apply to positions relative to it
     * @param flippedHeight see {@link RenderTarget#flippedHeight}
     * @return false if our shader cannot do what BTA's would
     */
    static boolean setUniforms(
            ShaderProgram ours, ShaderProgram original, TerrainRegions regions, Vector3d camera, int flippedHeight) {
        Matrix4fc projection = GLRenderer.projectionM4f(), model = GLRenderer.modelM4f();
        if (!isOrdinaryPerspective(projection)) return false;

        // Light depends on the angle between a face and the lamp. BTA's shader rotates every face to find it. Rotating
        // the two lamps the other way gives the same angle, as long as the matrix does nothing but rotate.
        var rotation = GLRenderer.globalGetNormalTransformMatrix()
                .mul(model, new Matrix4f())
                .get3x3(new Matrix3f());
        var inverse = rotation.transpose(new Matrix3f());
        boolean onlyRotates = inverse.mul(rotation, new Matrix3f()).equals(new Matrix3f(), 1e-4f);
        if (!onlyRotates) return false;

        double blockX = Math.floor(camera.x), blockY = Math.floor(camera.y), blockZ = Math.floor(camera.z);
        var matrix = new Matrix4d(projection)
                .mul(new Matrix4d(GLRenderer.viewM4f()))
                .mul(new Matrix4d(model))
                .translate(blockX - camera.x, blockY - camera.y, blockZ - camera.z);
        var uniforms = new UniformWriter(ours);
        uniforms.matrix(matrix);
        double maxDirLen = pixelToDirection(uniforms, original, projection, flippedHeight);

        int tint = GLRenderer.getColor();
        uniforms.floats(
                Color.redFromInt(tint) / 255f,
                Color.greenFromInt(tint) / 255f,
                Color.blueFromInt(tint) / 255f,
                Color.alphaFromInt(tint) / 255f);

        var fog = GLRenderer.getFogState();
        float fogScale = 1 / (fog.fogEnd - fog.fogStart);
        uniforms.floats(fog.fogColor);
        uniforms.floats(-fog.fogStart * fogScale, fogScale, fog.fogDensity, GLRenderer.getLightMapStrength());

        // BTA has another brightness for the second light, but its shader uses the first one for both.
        var light = GLRenderer.globalGetLight0();
        if (GLRenderer.globalGetLightEnabled()) {
            uniforms.floats(GLRenderer.globalGetLightModelAmbient()).floats(light.diffuse);
        } else {
            uniforms.floats(1, 1, 1, 1).floats(0, 0, 0, 0);
        }
        lightDirection(uniforms, light.position, inverse);
        lightDirection(uniforms, GLRenderer.globalGetLight1().position, inverse);
        float noFogW = Float.MAX_VALUE, fogStartSq = 0;
        if (fog.fogMode.ordinal() == 0 && fog.fogStart > 0 && fog.fogEnd > fog.fogStart) {
            noFogW = (float) (maxDirLen / fog.fogStart * 1.001);
            fogStartSq = fog.fogStart * fog.fogStart * 0.999f;
        }
        uniforms.floats(GLRenderer.getAlphaTest(), noFogW, fogStartSq, 0);

        for (int region = 0; region < TerrainRegions.MAX_REGIONS; region++) {
            double x = regions.x(region) - blockX, z = regions.z(region) - blockZ;
            uniforms.floats((float) x, (float) -blockY, (float) z, 0);
        }
        return true;
    }

    /** Only then the distance of a pixel follows from its place in the picture and gl_FragCoord.w. */
    private static boolean isOrdinaryPerspective(Matrix4fc projection) {
        var expected = new Matrix4f().zero();
        expected.m00(projection.m00()).m11(projection.m11());
        expected.m20(projection.m20()).m21(projection.m21()).m22(projection.m22());
        expected.m32(projection.m32()).m23(-1);
        return expected.equals(projection, 0);
    }

    /** What BTA's shader does with the inverse matrix for every pixel. Returns an upper bound on direction length. */
    private static double pixelToDirection(
            UniformWriter uniforms, ShaderProgram original, Matrix4fc projection, int flippedHeight) {
        int viewport = original.uniformLocations.get("uViewPortSize");
        double width = original.uniforms.getFloat(viewport), height = original.uniforms.getFloat(viewport + 4);
        double scaleX = 2 / width / projection.m00(), scaleY = 2 / height / projection.m11();
        double startX = (projection.m20() - 1) / (double) projection.m00();
        double startY = (projection.m21() - 1) / (double) projection.m11();
        if (flippedHeight > 0) {
            startY += scaleY * flippedHeight;
            scaleY = -scaleY;
        }
        uniforms.floats((float) scaleX, (float) scaleY, (float) startX, (float) startY);
        double maxX = Math.max(Math.abs(startX), Math.abs(startX + width * scaleX));
        double ySpan = flippedHeight > 0 ? Math.max(height, flippedHeight) : height;
        double maxY = Math.max(Math.abs(startY), Math.abs(startY + ySpan * scaleY));
        return Math.sqrt(maxX * maxX + maxY * maxY + 1.0);
    }

    private static void lightDirection(UniformWriter uniforms, Vector4fc light, Matrix3f inverse) {
        var direction = inverse.transform(new Vector3f(light.x(), light.y(), light.z()));
        uniforms.floats(direction.x, direction.y, direction.z, 0);
    }

    /** What the pipeline has to know of the game's current state. See {@link ShaderFeatures}. */
    static int currentFeatures(BlockAtlas atlas) {
        int features = ShaderFeatures.fog(GLRenderer.getFogState().fogMode.ordinal());
        if (atlas.meshesAreUpToDate()) features |= ShaderFeatures.QUAD_FLAGS;
        if (GLRenderer.getLightMapStrength() == 1.0f) features |= ShaderFeatures.FULL_LIGHTMAP;
        if (hasNoMipmaps(OpenGlState.currentProgram())) features |= ShaderFeatures.NO_MIPMAPS;
        return features;
    }

    private static boolean hasNoMipmaps(ShaderProgram program) {
        return !showsMipmaps(program, "colortex")
                && !showsMipmaps(program, "lighttex")
                && !showsMipmaps(program, "emissivetex")
                && !showsMipmaps(program, "colormasktex");
    }

    private static boolean showsMipmaps(ShaderProgram program, String uniform) {
        var texture = GammaCurve.texture(program, uniform);
        return texture != null && texture.showsSeveralLevels();
    }

    /** Whether nothing but the block texture decides which pixels are there. */
    static boolean alphaComesFromTexture(BlockAtlas atlas) {
        if (!atlas.meshesAreUpToDate()) return false;
        var lightmap = GammaCurve.texture(OpenGlState.currentProgram(), "lighttex");
        if (lightmap == null || lightmap.opacity == null || !lightmap.opacity.isSolid) return false;
        // Next to a hole, blurring can leave as little as a quarter at the corner of an opaque quad.
        return Color.alphaFromInt(GLRenderer.getColor()) == 255 && GLRenderer.getAlphaTest() <= 0.25f;
    }
}
