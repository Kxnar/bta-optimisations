package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlState.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static dev.kxnar.bta.vulkan.VulkanRenderer.draws;
import static dev.kxnar.bta.vulkan.VulkanRenderer.pipelines;
import static dev.kxnar.bta.vulkan.VulkanRenderer.terrain;
import static org.lwjgl.opengl.GL11.GL_LEQUAL;

import org.joml.Vector3d;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkRect2D;

/** Draws packets of terrain with {@link TerrainShaders}, or with whatever shader is in use if that does not suit. */
final class TerrainDraws {
    private TerrainDraws() {}

    /** The program of {@link OcclusionProbe}, or null if the GPU cannot do that. */
    static ShaderProgram probe;

    static void open() {
        if (!gpu.probes) return;
        try (var stack = MemoryStack.stackPush()) {
            probe = OcclusionProbe.link(stack);
        }
    }

    static void close() {
        if (probe != null) probe.release();
    }

    /** Our replacement for the current program with all it needs, or null if there is none. */
    private static ShaderProgram replacement(Vector3d camera) {
        var program = currentProgram();
        if (program == null || program.terrainReplacement == null) return null;
        var ours = program.terrainReplacement;
        int flippedHeight = RenderTargets.current().flippedHeight();
        return TerrainShaders.fill(program, ours, flippedHeight, camera) ? ours : null;
    }

    private static int quadFlagFeatures() {
        return terrain.flagsValid() ? ShaderFeatures.QUAD_FLAGS : 0;
    }

    private static int mergedQuadFeatures() {
        if (!terrain.greedy()) return 0;
        return ShaderFeatures.MERGED_QUADS | (terrain.atlasMips() ? ShaderFeatures.ATLAS_MIPMAPS : 0);
    }

    /**
     * Draws a pass that {@link TerrainRenderer#record} fills in later.
     * @return false if our shader does not suit
     */
    static boolean draw(int pass, Vector3d camera) {
        var program = replacement(camera);
        if (program == null || viewport[2] <= 0 || viewport[3] <= 0) return false;
        var target = RenderTargets.current();
        try (var stack = MemoryStack.stackPush()) {
            var area = VkRect2D.calloc(stack);
            if (!RenderPasses.findArea(target, area)) return false;
            draws.startDraw(program, 16);
            boolean solid = pass == TerrainRenderer.SOLID;
            // The second pass can come after an early submission, when nothing is left to record.
            if (solid || terrain.which != gpu.frame()) terrain.claim();
            int features = quadFlagFeatures() | ShaderFeatures.currentLighting();
            if (!solid) {
                var state = draws.quadState(program, target, features | mergedQuadFeatures());
                draws.drawTerrain(stack, program, area, state, pass);
                return true;
            }
            boolean alphaFromTexture = terrain.whole(GammaCurve.texture(currentProgram(), "lighttex"));
            if (alphaFromTexture) features |= ShaderFeatures.ALPHA_FROM_TEXTURE;
            var state = draws.quadState(program, target, features);
            choosePipelines(program, target, state, alphaFromTexture);
            draws.drawTerrain(stack, program, area, state, pass);
            return true;
        }
    }

    /** The solid pass changes between pipelines with the same state but other features. */
    private static void choosePipelines(
            ShaderProgram program, RenderTarget target, PipelineState state, boolean alphaFromTexture) {
        int merged = mergedQuadFeatures();
        long withHoles = pipelines.get(program, state);
        long mergedWithHoles = pipelines.get(program, state.withFeatures(merged));
        long withoutHoles = alphaFromTexture
                ? pipelines.get(program, state.withFeatures(merged | ShaderFeatures.NO_HOLES))
                : mergedWithHoles;
        boolean canProbe = probe != null
                && target.color != null
                && target.depth != null
                && depthTest
                && depthWrite
                && depthFunction == GL_LEQUAL;
        long probing = canProbe
                ? pipelines.get(probe, PipelineState.occlusionProbe(target.color.format, target.depth.format))
                : 0;
        terrain.target(target, withHoles, withoutHoles, mergedWithHoles, probing);
    }

    /**
     * Draws a finished list.
     * @return false if our shader does not suit
     */
    static boolean drawList(int[] list, int draws, Vector3d camera) {
        var program = replacement(camera);
        if (program == null) return false;
        int features = terrain.greedy() ? mergedQuadFeatures() | ShaderFeatures.currentLighting() : 0;
        VulkanRenderer.draws.drawQuads(program, terrain.buffer(), list, draws, features);
        return true;
    }

    /** Draws a finished list with the current program, which has to be made for vertices of terrain. */
    static void drawListWithCurrentProgram(int[] list, int draws) {
        var program = currentProgram();
        need(program != null && program.packetModule != 0, "terrain without its shader");
        VulkanRenderer.draws.drawQuads(program, terrain.buffer(), list, draws, 0);
    }
}
