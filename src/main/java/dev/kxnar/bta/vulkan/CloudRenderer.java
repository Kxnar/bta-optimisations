package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanRenderer.draws;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.util.shaderc.Shaderc.*;

import dev.kxnar.bta.texture.ShaderSources;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.BitSet;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.core.util.helper.Color;
import org.joml.Matrix4d;
import org.lwjgl.system.MemoryStack;

/**
 * Draws BTA's fancy clouds in one pass.
 *
 * <p>Clouds are a texture of 256 by 256 cells, 12 blocks wide each. BTA draws a wall through every row and every
 * column of cells across the whole sky, and leaves out the pixels where the texture has no cloud, first for the depth
 * and then once more for the colour.
 *
 * <p>From outside, only the borders of clouds can be seen, and the top or bottom that faces the camera is in front of
 * all walls. So this draws that side first, and then the borders from the nearest to the furthest.
 */
public final class CloudRenderer {
    private CloudRenderer() {}

    /** Digests of the shader of BTA that this stands in for. It is not used with the shader of a texture pack. */
    private static final String VERTEX = "5aa35060aed441cf6d53b684c9812311666e5dc9d60e329b37ce8c0435c190c4",
            FRAGMENT = "fa080e268d64ca715be96e56471e34222875bb9a75355b76bd609aaba6d579d1";

    /** Width and height of the texture. */
    private static final int CELLS = 256;
    /** Of the uniform block in clouds.glsl. */
    private static final int UNIFORM_BYTES = 176;

    private static final int BYTES_FOR_DRAW = 4096;

    /** BTA's program that the two below were made for, whether they could be made or not. */
    private static ShaderProgram original;

    /** Null if BTA's program is not the one we know. */
    static ShaderProgram layer, walls;

    // What the walls were made from.

    private static VulkanTexture texture;
    private static int textureVersion;
    private static float alphaTest;
    private static int cellX, cellZ, radius;

    /** The cells of the texture that have a cloud, row by row. */
    private static final BitSet clouds = new BitSet(CELLS * CELLS);

    /**
     * A wall is one int, which cloud_walls.vert takes apart again. Bits 0-9 are x and bits 10-19 are z, both in cells
     * from the camera's plus {@link #CENTER}, so that they are never negative. Bits 20-21 are the side of the cell.
     */
    private static final int CENTER = 512, COORDINATE_MASK = 1023, Z_SHIFT = 10, SIDE_SHIFT = 20;

    private static final int LOW_X = 0, HIGH_X = 1, LOW_Z = 2, HIGH_Z = 3;
    private static int[] sortedWalls = new int[4096], unsortedWalls = new int[4096];
    private static int wallCount;

    /** Makes the programs if they are missing. Returns whether there are any. */
    static boolean link() {
        var program = OpenGlState.programs.get(Shaders.CLOUDS.id());
        if (program == null || program.modules[ShaderProgram.VERTEX] == 0) return false;
        if (program != original) {
            original = program;
            release();
            if (isOriginal(program)) {
                int texture = program.uniformLocations.get("colortex") - ShaderProgram.FIRST_TEXTURE;
                int[] units = new int[ShaderBindings.MAX_TEXTURES];
                units[0] = program.textureUnits[texture];
                layer = program("cloud_layer", units);
                walls = program("cloud_walls", units);
            }
        }
        return layer != null;
    }

    private static boolean isOriginal(ShaderProgram program) {
        if (program.stages.size() != 2) return false;
        for (var stage : program.stages) {
            String expected = stage.index() == ShaderProgram.VERTEX ? VERTEX : FRAGMENT;
            if (!ShaderSources.digest(stage.source).equals(expected)) return false;
        }
        return true;
    }

    private static ShaderProgram program(String name, int[] units) {
        var program = new ShaderProgram(units);
        program.name = name;
        program.uniformBytes = UNIFORM_BYTES;
        program.textureCount = 1;
        program.fragmentSource = ShaderFiles.read(name + ".frag");
        try (var stack = MemoryStack.stackPush()) {
            program.packetModule =
                    ShaderCache.module(stack, ShaderFiles.read(name + ".vert"), shaderc_vertex_shader, name);
            program.modules[ShaderProgram.FRAGMENT] =
                    ShaderCache.module(stack, program.fragmentSource, shaderc_fragment_shader, name);
        }
        return program;
    }

    static void release() {
        if (layer == null) return;
        for (var program : new ShaderProgram[] {layer, walls}) {
            VulkanRenderer.pipelines.drop(program);
            program.release();
        }
        layer = walls = null;
    }

    /**
     * Uses BTA's model matrix, colour, blending and texture, which have to be in place.
     *
     * @param x,z the camera in cells, from 0 to 2048
     * @param reach what BTA calls the radius. Each step of it is 8 cells.
     * @param above whether the camera is above the clouds. It must not be among them.
     * @return false if BTA has to draw them itself
     */
    public static boolean draw(float x, float z, int reach, boolean above) {
        if (PictureComparison.withoutShortcuts() || !link()) return false;
        var image = OpenGlState.textureOfUnit(layer.textureUnits[0]);
        if (image == null || image.id == 0 || image.width != CELLS || image.height != CELLS) return false;
        if (!image.isSampledExactly() || !image.repeats()) return false;

        // BTA's shader leaves out every pixel if the eye is in a liquid.
        boolean isEyeInLiquid = original.uniforms.getInt(original.uniformLocations.get("isEyeInLiquid")) != 0;
        if (isEyeInLiquid) return true;

        int newX = (int) Math.floor(x), newZ = (int) Math.floor(z);
        updateWalls(image, GLRenderer.getAlphaTest(), newX, newZ, reach);
        setUniforms(layer, x - newX, z - newZ, reach);
        setUniforms(walls, x - newX, z - newZ, reach);

        // The camera can see a wall from both sides.
        boolean culling = OpenGlState.culling;
        OpenGlState.culling = false;
        drawQuads(layer, 1, above ? 1 : 0);
        if (wallCount > 0) {
            // With room for what the draw itself needs, so that both end up in the same submission.
            submissions.ensure(wallCount * Integer.BYTES + BYTES_FOR_DRAW);
            int offset = submissions.reserve(wallCount * Integer.BYTES, 16);
            for (int i = 0; i < wallCount; i++) submissions.data().putInt(offset + i * Integer.BYTES, sortedWalls[i]);
            drawQuads(walls, wallCount, offset / Integer.BYTES);
        }
        OpenGlState.culling = culling;
        return true;
    }

    private static void drawQuads(ShaderProgram program, int quads, int instance) {
        int[] command = {quads * 6, 1, 0, 0, instance};
        draws.drawQuads(program, submissions.uploads().id, command, 1, 0);
    }

    private static void setUniforms(ShaderProgram program, float inCellX, float inCellZ, int reach) {
        var model = GLRenderer.modelM4f();
        var matrix = new Matrix4d(GLRenderer.projectionM4f())
                .mul(new Matrix4d(GLRenderer.viewM4f()))
                .mul(new Matrix4d(model));
        int tint = GLRenderer.getColor();
        // BTA's shader for clouds has the fog end later, and gives its start as a part of that.
        var fog = GLRenderer.getFogState();
        float end = fog.fogEnd * 1.5f, start = fog.fogStart / end;
        new UniformWriter(program)
                .matrix(matrix)
                .matrix(model)
                .floats(
                        Color.redFromInt(tint) / 255f,
                        Color.greenFromInt(tint) / 255f,
                        Color.blueFromInt(tint) / 255f,
                        Color.alphaFromInt(tint) / 255f)
                .floats(inCellX, inCellZ)
                .floats(cellX & CELLS - 1, cellZ & CELLS - 1)
                .floats(1 / end / (1 - start), -start / (1 - start))
                .floats(alphaTest, (reach + 1) * 8);
    }

    // ---- Finding the walls. They stay the same until the camera enters another cell.

    private static void updateWalls(VulkanTexture image, float newAlphaTest, int newX, int newZ, int newRadius) {
        boolean isSameTexture = image == texture && image.version == textureVersion && newAlphaTest == alphaTest;
        if (isSameTexture && newX == cellX && newZ == cellZ && newRadius == radius) return;
        if (!isSameTexture) {
            texture = image;
            textureVersion = image.version;
            alphaTest = newAlphaTest;
            readTexture();
        }
        cellX = newX;
        cellZ = newZ;
        radius = newRadius;
        findWalls();
        sortWalls();
    }

    private static void readTexture() {
        var pixels = ByteBuffer.allocateDirect(4 * CELLS * CELLS);
        texture.read(0, 0, 0, CELLS, CELLS, pixels);
        for (int i = 0; i < CELLS * CELLS; i++) {
            int alpha = pixels.get(4 * i + 3) & 255;
            clouds.set(i, alpha / 255f >= alphaTest);
        }
    }

    /**
     * Whether there is a cloud this many cells from the camera's. The texture repeats every 256 cells, and
     * {@code & CELLS - 1} keeps the lowest 8 bits, which is the remainder, also of negative numbers: -1 becomes 255.
     */
    private static boolean isCloud(int x, int z) {
        return clouds.get((z + cellZ & CELLS - 1) * CELLS + (x + cellX & CELLS - 1));
    }

    /** Finds the walls that face the camera, and have no cloud in front of them. */
    private static void findWalls() {
        wallCount = 0;
        // BTA's walls reach further than its layers to one side. There, all of them can be seen.
        int low = -(radius + 1) * 8, high = (radius + 2) * 8, edge = high - 8;
        for (int z = low; z < high; z++) {
            for (int x = low; x < high; x++) {
                if (!isCloud(x, z)) continue;
                boolean isPastLayers = x >= edge || z >= edge;
                if (x > 0 && (isPastLayers || !isCloud(x - 1, z))) addWall(x, z, LOW_X);
                if (x < 0 && (isPastLayers || !isCloud(x + 1, z))) addWall(x, z, HIGH_X);
                if (z > 0 && (isPastLayers || !isCloud(x, z - 1))) addWall(x, z, LOW_Z);
                if (z < 0 && (isPastLayers || !isCloud(x, z + 1))) addWall(x, z, HIGH_Z);
            }
        }
    }

    private static void addWall(int x, int z, int side) {
        if (wallCount == unsortedWalls.length) unsortedWalls = Arrays.copyOf(unsortedWalls, wallCount * 2);
        unsortedWalls[wallCount++] = x + CENTER | z + CENTER << Z_SHIFT | side << SIDE_SHIFT;
    }

    /** Sorts them by their distance with a <a href="https://en.wikipedia.org/wiki/Counting_sort">counting sort</a>. */
    private static void sortWalls() {
        if (sortedWalls.length < unsortedWalls.length) sortedWalls = new int[unsortedWalls.length];
        int[] starts = new int[2 * CENTER + 1];
        for (int i = 0; i < wallCount; i++) starts[distance(unsortedWalls[i]) + 1]++;
        for (int i = 1; i < starts.length; i++) starts[i] += starts[i - 1];
        for (int i = 0; i < wallCount; i++) sortedWalls[starts[distance(unsortedWalls[i])]++] = unsortedWalls[i];
    }

    private static int distance(int wall) {
        int x = (wall & COORDINATE_MASK) - CENTER, z = (wall >> Z_SHIFT & COORDINATE_MASK) - CENTER;
        return Math.abs(x) + Math.abs(z);
    }
}
