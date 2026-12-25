package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlState.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.PROFILE;
import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;
import static dev.kxnar.bta.vulkan.VulkanRenderer.draws;
import static dev.kxnar.bta.vulkan.VulkanRenderer.pipelines;
import static dev.kxnar.bta.vulkan.VulkanRenderer.recorder;
import static org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_fragment_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_vertex_shader;

import org.lwjgl.system.MemoryStack;

/**
 * Draws the sky after the world. BTA clears the picture, draws the sky and then the world on top of most of it. Here
 * the clear leaves out the colour, and what belongs to the sky is set aside. In the end both only go to pixels where
 * nothing else has been drawn. Those still have the depth that the clear has given them.
 */
public final class LateBackground {
    private LateBackground() {}

    /** Covers the screen with one triangle. Null if the GPU cannot test for the depth of the clear. */
    static ShaderProgram program;

    private static final RenderTarget target = new RenderTarget();
    private static float[] color;
    /** Whether the background still has to be drawn, and whether draws belong to it at the moment. */
    private static boolean waiting, aside;

    static void open() {
        if (!gpu.bounds) return;
        try (var stack = MemoryStack.stackPush()) {
            program = new ShaderProgram();
            program.name = "background";
            program.modules[ShaderProgram.VERTEX] =
                    ShaderCache.module(stack, VERTEX_SHADER, shaderc_vertex_shader, program.name);
            program.modules[ShaderProgram.FRAGMENT] =
                    ShaderCache.module(stack, FRAGMENT_SHADER, shaderc_fragment_shader, program.name);
        }
    }

    static void close() {
        if (program != null) program.release();
    }

    /** Takes the place of a glClear for colour and depth, before the sky. */
    public static void begin() {
        if (!isPossible()) {
            RenderPasses.clear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            return;
        }
        var current = RenderTargets.current();
        try (var stack = MemoryStack.stackPush()) {
            RenderPasses.begin(stack, current, RenderPasses.DISCARD_COLOR | GL_DEPTH_BUFFER_BIT);
        }
        color = RenderPasses.clearColor(current);
        target.color = current.color;
        target.depth = current.depth;
        waiting = true;
    }

    private static boolean isPossible() {
        if (program == null || waiting || PictureComparison.withoutShortcuts()) return false;
        var current = RenderTargets.current();
        boolean clearsEverything =
                !scissorTest && depthWrite && clearDepth == 1 && colorMask == PipelineState.ALL_CHANNELS;
        return clearsEverything && current.color != null && current.depth != null;
    }

    /** Whether the following draws belong to the background. They keep their order among themselves. */
    public static void setAside(boolean on) {
        if (!waiting || on == aside) return;
        aside = on;
        recorder.setAside(on);
        // They are recorded at another time, so neither part may rely on what the other one has bound.
        draws.bound.forget();
    }

    static boolean isAside() {
        return aside;
    }

    /** Fills in the background wherever nothing has been drawn. Later draws may blend with it. */
    public static void finish() {
        if (!waiting) return;
        if (PROFILE) FrameTimes.enter("sky");
        setAside(false);
        waiting = false;
        int width = target.color.width, height = target.color.height;
        try (var stack = MemoryStack.stackPush()) {
            RenderPasses.begin(stack, target);
        }
        recorder.pipeline(pipelines.get(program, PipelineState.background(target.color.format, target.depth.format)));
        recorder.viewport(0, 0, width, height, 0);
        recorder.scissor(0, 0, width, height);
        recorder.constants(ShaderBindings.FILL_COLOUR, color);
        recorder.draw(0, 3, 1);
        recorder.addLate();
        draws.bound.forget();
    }

    private static final String VERTEX_SHADER = """
        #version 450
        void main() { gl_Position=vec4(vec2(gl_VertexIndex&1,gl_VertexIndex>>1)*4.0-1.0,0.0,1.0); }
        """;
    private static final String FRAGMENT_SHADER = """
        #version 450
        layout(push_constant) uniform Fill { layout(offset=64) vec4 colour; };
        layout(location=0) out vec4 result;
        void main() { result=colour; }
        """;
}
