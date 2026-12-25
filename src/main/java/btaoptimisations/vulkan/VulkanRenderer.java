package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.*;
import static org.lwjgl.opengl.GL11.GL_RGBA;
import static org.lwjgl.vulkan.VK13.VK_FORMAT_R8G8B8A8_UNORM;

import java.nio.ByteBuffer;

/** The parts of the Vulkan renderer. There is one of each, from when the game opens its window until it closes it. */
final class VulkanRenderer {
    private VulkanRenderer() {}

    static final Submissions submissions = new Submissions();
    static final SceneRecorder recorder = new SceneRecorder();
    static final PipelineLibrary pipelines = new PipelineLibrary();
    static final DrawCalls draws = new DrawCalls();
    static final TerrainRenderer terrain = new TerrainRenderer();

    /** Stands in for textures that a shader wants and the game has not set. */
    static final VulkanTexture white = new VulkanTexture();

    static void start(long window) {
        FailedStarts.starting();
        gpu.open(window);
        submissions.open();
        ShaderCache.open();
        recorder.start();
        pipelines.open();
        draws.open();
        LateBackground.open();
        terrain.open();
        OpenGlState.vertexArrays.put(0, new VertexArray());
        OpenGlState.textures.put(0, new VulkanTexture());
        white.allocate(1, 1, VK_FORMAT_R8G8B8A8_UNORM, false);
        white.upload(0, 0, 0, 1, 1, GL_RGBA, ByteBuffer.allocate(4).putInt(0, 0xffffffff));
    }

    static void close() {
        terrain.close();
        OpenGlState.release();
        white.release();
        CloudRenderer.release();
        LateBackground.close();
        pipelines.close();
        submissions.close();
        gpu.close();
        if (PROFILE) FrameTimes.report(VulkanWindow.swapchain.picturesShown);
    }
}
