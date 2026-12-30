package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;
import static dev.kxnar.bta.vulkan.VulkanRenderer.draws;
import static dev.kxnar.bta.vulkan.VulkanRenderer.pipelines;
import static dev.kxnar.bta.vulkan.VulkanRenderer.recorder;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.opengl.GL11.GL_BACK;
import static org.lwjgl.opengl.GL11.GL_CCW;
import static org.lwjgl.opengl.GL11.GL_LEQUAL;
import static org.lwjgl.vulkan.VK10.vkCmdDrawIndexedIndirect;

import dev.kxnar.bta.mesh.AtlasTransparency;
import dev.kxnar.bta.mesh.MeshPacket;
import dev.kxnar.bta.mesh.VisibleSections;
import dev.kxnar.bta.startup.Audit;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.core.world.World;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkRect2D;

/**
 * Draws all blocks. In every frame, BTA first calls {@link #solid}, and later {@link #water} for whatever is translucent.
 *
 * <p>The meshes come from {@link VisibleSections} and stay in {@link TerrainMemory}. {@link SolidTerrainPass} finds out
 * what the camera sees and draws that, on another thread. If BTA's terrain shader has been replaced, for example by a
 * texture pack, {@link PlainTerrain} draws instead, without most of the shortcuts.
 */
public final class TerrainRenderer implements MeshPacket.Store {
    private static final boolean MAY_TEST = !Boolean.getBoolean("btaopt.disable.probes");
    private static final int FRAMES_BETWEEN_AUDITS = 16;

    private final TerrainMemory memory = new TerrainMemory();
    private final BlockAtlas atlas = new BlockAtlas();
    private final TerrainPlanner planner = new TerrainPlanner();
    /** See {@link OcclusionTests}. Null if the GPU cannot do that. */
    ShaderProgram occlusionTest;

    /** For each submission that can be in flight. */
    private final TerrainCommands[] commandsBySubmission = new TerrainCommands[Submissions.COUNT];

    // The current frame.

    private TerrainRegions regions;
    /** What {@link SolidTerrainPass} has filled in or will, or null if it does not draw this frame. */
    private TerrainCommands commands;
    /** The number of the submission that those belong to. */
    private long submission = -1;

    private int frames;

    void open() {
        memory.open();
        if (gpu.fragmentsCanStore) {
            try (var stack = MemoryStack.stackPush()) {
                occlusionTest = TerrainShaders.occlusionTest(stack);
            }
        }
        VisibleSections.MAIN.setStore(this);
    }

    void close() {
        VisibleSections.MAIN.setStore(null);
        for (var each : commandsBySubmission) if (each != null) each.free();
        if (occlusionTest != null) occlusionTest.release();
        memory.close();
    }

    // ---- Meshes, for VisibleSections.

    @Override
    public int put(MeshPacket packet) {
        return memory.put(packet);
    }

    @Override
    public void free(int address, int units) {
        memory.free(address, units);
    }

    @Override
    public void expect(int columns) {
        pipelines.prepareForWorld();
        memory.expect(columns);
    }

    @Override
    public AtlasTransparency atlasTransparency() {
        return atlas.update();
    }

    /** VkBuffer with all meshes. */
    long buffer() {
        return memory.buffer();
    }

    // ---- Drawing.

    /**
     * Finds and draws what the camera sees, except for water.
     * @param camera BTA's matrices apply to positions relative to it
     * @return the number of draw calls, for the debug screen
     */
    public static int solid(World world, Vector3d camera) {
        return VulkanRenderer.terrain.drawSolid(world, camera);
    }

    /** Draws water and other translucent blocks. */
    public static int water(Vector3d camera) {
        return VulkanRenderer.terrain.drawWater(camera);
    }

    /** For the debug screen. */
    public static int visibleSections() {
        var view = VisibleSections.MAIN;
        view.takeBack();
        return view.visibleSolid.count + view.visibleWater.count;
    }

    private int drawSolid(World world, Vector3d camera) {
        var view = VisibleSections.MAIN;
        view.takeBack();
        memory.tidyUp();
        regions = TerrainRegions.of(view);
        commands = null;
        GLRenderer.globalSetUniforms(Shaders.TERRAIN);
        var shown = currentCamera(world, camera);
        int calls = 1;
        if (drawSolidWithOurShader(shown, camera)) {
            view.lend(recorder::finishAll);
        } else {
            view.update(shown.projection(), shown.view(), shown.x(), shown.y(), shown.z(), shown.isBuried());
            calls = PlainTerrain.drawSolid(view, regions, camera);
        }
        if (Audit.ON && frames++ % FRAMES_BETWEEN_AUDITS == 0) TerrainAudit.check(view, regions, camera);
        return calls;
    }

    private static TerrainCamera currentCamera(World world, Vector3d camera) {
        return new TerrainCamera(
                new Matrix4f(GLRenderer.projectionM4f()),
                GLRenderer.viewM4f().mul(GLRenderer.modelM4f(), new Matrix4f()),
                camera.x,
                camera.y,
                camera.z,
                VisibleSections.isBuried(world, camera.x, camera.y, camera.z),
                OpenGlState.culling && OpenGlState.frontFace == GL_CCW && OpenGlState.culledFace == GL_BACK,
                GameSettings.TRANSPARENCY_DEPTH_CHECK.value);
    }

    private boolean drawSolidWithOurShader(TerrainCamera shown, Vector3d camera) {
        // The lists of a submission that already has a view are in use until the GPU is done with it.
        if (submission == submissions.number()) submissions.next();
        return draw(camera, (stack, program, area) -> {
            commands = commandsForThisSubmission();
            var target = RenderTargets.current();
            int features = TerrainShaders.currentFeatures(atlas);
            boolean alphaFromTexture = TerrainShaders.alphaComesFromTexture(atlas);
            if (alphaFromTexture) features |= ShaderFeatures.ALPHA_FROM_TEXTURE;
            var withHoles = draws.quadState(program, target, features);
            var withoutHoles = alphaFromTexture ? withHoles.withFeatures(ShaderFeatures.NO_HOLES) : withHoles;
            var chosen = new SolidTerrainPass.Pipelines(
                    pipelines.get(program, withHoles), pipelines.get(program, withoutHoles), testPipeline(target));

            draws.startTerrain(stack, program, area, withHoles);
            var continued = chosen.occlusionTest() == 0 ? null : SolidTerrainPass.Target.of(target);
            var pass = new SolidTerrainPass(commands, planner, regions, shown, chosen, continued);
            recorder.terrain(pass::record, true);
        });
    }

    private long testPipeline(RenderTarget target) {
        boolean canTest = MAY_TEST
                && occlusionTest != null
                && target.color != null
                && target.depth != null
                && OpenGlState.depthTest
                && OpenGlState.depthWrite
                && OpenGlState.depthFunction == GL_LEQUAL;
        if (!canTest) return 0;
        return pipelines.get(occlusionTest, PipelineState.occlusionTest(target.color.format, target.depth.format));
    }

    private int drawWater(Vector3d camera) {
        GLRenderer.globalSetUniforms(Shaders.TERRAIN);
        if (commands != null && drawWaterWithOurShader(camera)) return 1;
        VisibleSections.MAIN.takeBack();
        return PlainTerrain.drawWater(VisibleSections.MAIN, regions, camera);
    }

    private boolean drawWaterWithOurShader(Vector3d camera) {
        return draw(camera, (stack, program, area) -> {
            if (submission != submissions.number()) {
                // Something has sent off the submission since the solid pass.
                var earlier = commands;
                commands = commandsForThisSubmission();
                commands.copyWater(earlier);
            }
            int features = TerrainShaders.currentFeatures(atlas);
            if (TerrainShaders.alphaComesFromTexture(atlas)) features |= ShaderFeatures.ALPHA_FROM_TEXTURE;
            boolean onlyDepth = OpenGlState.colorMask == 0
                    && OpenGlState.depthTest
                    && OpenGlState.depthWrite
                    && OpenGlState.depthFunction == GL_LEQUAL;
            if (onlyDepth) features |= ShaderFeatures.ONLY_DEPTH;
            draws.startTerrain(stack, program, area, draws.quadState(program, RenderTargets.current(), features));
            // This may be recorded before the solid pass is, which also makes the list for the water.
            if (submissions.current().hasSecondPart()) VisibleSections.MAIN.takeBack();
            var drawn = commands;
            recorder.terrain(to -> recordWater(to, drawn, onlyDepth), false);
        });
    }

    /** Uses every second draw of the list, see {@link TerrainCommands#water}. */
    private static void recordWater(VkCommandBuffer to, TerrainCommands commands, boolean onlyDepth) {
        if (commands.water.count == 0) return;
        long first = commands.waterStart + (onlyDepth ? 1 : 0);
        vkCmdDrawIndexedIndirect(
                to, commands.buffer(), first * DrawList.BYTES, commands.water.count / 2, 2 * DrawList.BYTES);
    }

    private interface Drawing {
        void run(MemoryStack stack, ShaderProgram program, VkRect2D area);
    }

    /**
     * Prepares our shader for the game's current state.
     * @return false if it does not suit, or if nothing would be visible
     */
    private boolean draw(Vector3d camera, Drawing drawing) {
        if (PictureComparison.withoutShortcuts()) return false;
        var original = OpenGlState.currentProgram();
        if (original == null || original.terrainReplacement == null) return false;
        var ours = original.terrainReplacement;
        var target = RenderTargets.current();
        if (!TerrainShaders.setUniforms(ours, original, regions, camera, target.flippedHeight())) return false;
        if (OpenGlState.viewport[2] <= 0 || OpenGlState.viewport[3] <= 0) return false;
        try (var stack = MemoryStack.stackPush()) {
            var area = VkRect2D.calloc(stack);
            if (!RenderPasses.findArea(target, area)) return false;
            draws.startDraw(ours, 0);
            drawing.run(stack, ours, area);
            return true;
        }
    }

    private TerrainCommands commandsForThisSubmission() {
        if (planner.resize(VisibleSections.MAIN.solid.length)) {
            // The answers that they wait for are about other sections.
            for (var each : commandsBySubmission) if (each != null) each.clear();
        }
        int index = submissions.index();
        if (commandsBySubmission[index] == null) commandsBySubmission[index] = new TerrainCommands();
        var reused = commandsBySubmission[index];
        reused.finish(planner.wasSeen());
        submission = submissions.number();
        return reused;
    }

    /** Draws a list for {@link TerrainAudit}. Returns false if our shader does not suit. */
    boolean drawAll(DrawList list, Vector3d camera) {
        return draw(camera, (stack, program, area) -> draws.drawQuads(program, buffer(), list.words, list.count, 0));
    }
}
