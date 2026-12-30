package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlState.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static dev.kxnar.bta.vulkan.VulkanRenderer.pipelines;
import static dev.kxnar.bta.vulkan.VulkanRenderer.recorder;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static dev.kxnar.bta.vulkan.VulkanRenderer.terrain;
import static org.lwjgl.opengl.GL41.*;
import static org.lwjgl.vulkan.VK13.*;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkRect2D;

/** Draws with the current settings and objects of OpenGL. */
final class DrawCalls {
    /** Quads have four vertices, and the numbers of those have to fit into the 16 bits of an index. */
    static final int MAX_QUADS = 1 << 14;

    static final int VERTICES_PER_FACE = 6;
    private static final int RED_GREEN_BLUE = 0b111;

    final BoundState bound = new BoundState();
    /** Two triangles for every four vertices. */
    private GpuBuffer quadIndices;
    /** How often something was drawn, for {@link FrameTimes}. */
    long count;

    void open() {
        quadIndices = gpu.memory.createForDraws(MAX_QUADS * VERTICES_PER_FACE * Short.BYTES);
        gpu.whenClosed(quadIndices::free);
        for (int quad = 0, offset = 0; quad < MAX_QUADS; quad++) {
            for (int corner : new int[] {0, 1, 2, 0, 2, 3}) {
                quadIndices.mapped.putShort(offset, (short) (quad * 4 + corner));
                offset += Short.BYTES;
            }
        }
    }

    /** glDrawArraysInstanced */
    void draw(int mode, int first, int vertices, int instances) {
        var program = currentProgram();
        need(program != null, "draw without shader");
        var target = RenderTargets.current();
        if (viewport[2] <= 0 || viewport[3] <= 0) return;
        var post = PostShaders.prepare(program, target, mode, first, vertices, instances);
        if (post != null) {
            drawPost(post, target);
            return;
        }
        var array = vertexArrays.get(vertexArray);
        int locations = program.vertexLocations;
        int verticesPerDraw = vertices;
        if (mode == GL_TRIANGLES && instances == 1 && blending && GammaCurve.appliesTo(target)) {
            verticesPerDraw = GammaCurve.verticesPerDraw(program, array, first, vertices);
        }
        try (var stack = MemoryStack.stackPush()) {
            var area = VkRect2D.calloc(stack);
            if (!RenderPasses.findArea(target, area)) return;
            array.storeStaticVertices(locations);
            var layout = array.layout(locations);
            for (int from = first; from < first + vertices; from += verticesPerDraw) {
                startDraw(program, array.uploadSize(locations));
                int features = colourFeatures(program, target, array, from, verticesPerDraw, instances);
                var state = state(target, mode, layout, false, features);
                prepare(stack, program, target, area, state, 0);
                bound.vertices(array, locations, state.vertexOffsets());
                recorder.draw(from, verticesPerDraw, instances);
                count++;
            }
        }
    }

    /**
     * Draws quads whose vertices the shader reads from a buffer by itself.
     * @param list VkDrawIndexedIndirectCommand, five words each
     * @param features {@link ShaderFeatures} besides those for colours
     */
    void drawQuads(ShaderProgram program, long buffer, int[] list, int draws, int features) {
        if (draws == 0 || viewport[2] <= 0 || viewport[3] <= 0) return;
        var target = RenderTargets.current();
        try (var stack = MemoryStack.stackPush()) {
            var area = VkRect2D.calloc(stack);
            if (!RenderPasses.findArea(target, area)) return;
            int bytes = draws * DrawList.BYTES;
            startDraw(program, bytes + 16);
            var state = quadState(program, target, features);
            prepare(stack, program, target, area, state, buffer);
            bound.quadIndices(quadIndices.id);
            int offset = submissions.reserve(bytes, 16);
            for (int i = 0; i < bytes / Integer.BYTES; i++) {
                submissions.data().putInt(offset + i * Integer.BYTES, list[i]);
            }
            recorder.drawList(submissions.uploads().id, offset, draws);
            count++;
        }
    }

    /** Prepares everything for draws of terrain by the {@link SceneRecorder}. */
    void startTerrain(MemoryStack stack, ShaderProgram program, VkRect2D area, PipelineState state) {
        prepare(stack, program, RenderTargets.current(), area, state, terrain.buffer());
        bound.quadIndices(quadIndices.id);
        count++;
    }

    /**
     * Has to come before anything is uploaded for a draw. If there is not enough space for all of it, a new
     * submission begins, which knows nothing of what has been bound before.
     * @param bytes for vertices and lists. This adds the uniforms, and what can get lost to alignment.
     */
    void startDraw(ShaderProgram program, int bytes) {
        bytes += program.uniformBytes + 4 * gpu.uniformAlignment + 256;
        for (int i = 0; i < ShaderProgram.BLOCKS.length; i++) {
            if (program.usesBlock[i]) bytes += uniformSizes[program.blockSlots[i]];
        }
        submissions.ensure(bytes);
        bound.startDraw();
    }

    PipelineState quadState(ShaderProgram program, RenderTarget target, int features) {
        int maxVertices = MAX_QUADS * VERTICES_PER_FACE;
        int allFeatures = features | colourFeatures(program, target, null, 0, maxVertices, 1);
        return state(target, GL_TRIANGLES, PipelineState.VertexLayout.NONE, true, allFeatures);
    }

    private static PipelineState state(
            RenderTarget target, int mode, PipelineState.VertexLayout layout, boolean pullsVertices, int features) {
        boolean testsDepth = depthTest && target.depth != null;
        int source = PipelineState.NO_BLENDING, destination = PipelineState.NO_BLENDING;
        if (usesLogicOperation()) source = PipelineState.LOGIC_OPERATION + logicFunction - GL_CLEAR;
        else if (blending) {
            source = blendSource;
            destination = blendDestination;
        }
        // Turning the picture around also turns the order in which the corners of a face are seen.
        int opposite = frontFace == GL_CCW ? GL_CW : GL_CCW;
        return new PipelineState(
                target.color == null ? 0 : target.color.format,
                target.depth == null ? 0 : target.depth.format,
                topology(mode),
                culling ? culledFace : 0,
                target.isWindow() ? opposite : frontFace,
                testsDepth ? depthFunction - GL_NEVER : PipelineState.NO_DEPTH_TEST,
                testsDepth && depthWrite,
                colorMask,
                source,
                destination,
                polygonOffset,
                layout.formats(),
                layout.strides(),
                layout.offsets(),
                pullsVertices,
                features,
                LateBackground.isAside());
    }

    private static int topology(int mode) {
        return switch (mode) {
            case GL_POINTS -> VK_PRIMITIVE_TOPOLOGY_POINT_LIST;
            case GL_LINES -> VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
            // Vulkan cannot draw the line from the last point back to the first. BTA does not use that.
            case GL_LINE_STRIP, GL_LINE_LOOP -> VK_PRIMITIVE_TOPOLOGY_LINE_STRIP;
            case GL_TRIANGLES -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            case GL_TRIANGLE_STRIP -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
            case GL_TRIANGLE_FAN -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN;
            default -> throw new IllegalStateException("drawing mode " + mode);
        };
    }

    /** What the shader does itself because a pass over the whole picture is left out. Only with colours=fast. */
    private static int colourFeatures(
            ShaderProgram program, RenderTarget target, VertexArray array, int first, int vertices, int instances) {
        int features = RenderTargets.isGraded(target) ? ColourGrade.mode(blending, blendDestination) : ColourGrade.NONE;
        boolean writesColour = (colorMask & RED_GREEN_BLUE) != 0;
        if (!GammaCurve.appliesTo(target) || !writesColour) return features;
        boolean hasSeparateAlpha =
                PipelineState.hasSeparateAlpha(blendSource) || PipelineState.hasSeparateAlpha(blendDestination);
        if (program.fragmentSource == null || usesLogicOperation() || hasSeparateAlpha) {
            GammaCurve.pauseBecause(program.name + " " + blendSource + " " + blendDestination);
            return features;
        }
        if (!blending || GammaCurve.replacesPixels(program, array, first, vertices, instances)) {
            return features | ShaderFeatures.gamma(GammaCurve.PLAIN);
        }
        GammaCurve.countRead(program, instances > 1 || vertices > VERTICES_PER_FACE);
        boolean changesDepth = depthTest && target.depth != null && depthWrite;
        boolean addsAlpha = blendSource == GL_SRC_ALPHA
                && (blendDestination == GL_ONE_MINUS_SRC_ALPHA || blendDestination == GL_ONE);
        if (!changesDepth && addsAlpha) features |= ShaderFeatures.SKIP_INVISIBLE;
        return features | ShaderFeatures.gamma(GammaCurve.READ);
    }

    private void drawPost(PostShaders.Prepared post, RenderTarget target) {
        try (var stack = MemoryStack.stackPush()) {
            var area = VkRect2D.calloc(stack);
            if (!RenderPasses.findArea(target, area)) return;
            startDraw(post.program(), 0);
            int depthFormat = post.omitDepth() || target.depth == null ? 0 : target.depth.format;
            var state = PipelineState.into(target.color.format, depthFormat)
                    .frontFace(0)
                    .withoutDepthTest()
                    .pullsVertices()
                    .features(post.features())
                    .build();
            long pipeline = pipelines.get(post.program(), state);
            RenderPasses.leaveFor(target);
            bound.bindings(post.program(), target, 0);
            if (post.omitDepth() || !RenderPasses.isOpen()) RenderPasses.begin(stack, target, post.passFlags());
            else RenderPasses.begin(stack, target);
            bound.pipeline(pipeline);
            bound.viewport(viewport, target.flippedHeight());
            bound.scissor(area);
            bound.polygonOffset(offsetUnits, offsetSlope);
            recorder.draw(0, 3, 1);
            count++;
        }
    }

    /** Binds everything but the vertices, and begins a render pass if it has to. */
    private void prepare(
            MemoryStack stack,
            ShaderProgram program,
            RenderTarget target,
            VkRect2D area,
            PipelineState state,
            long storage) {
        long pipeline = pipelines.get(program, state);
        RenderPasses.leaveFor(target);
        // Textures may have to change their layout, which cannot happen during a pass.
        bound.bindings(program, target, storage);
        RenderPasses.begin(stack, target);
        bound.pipeline(pipeline);
        bound.viewport(viewport, target.flippedHeight());
        bound.scissor(area);
        bound.polygonOffset(offsetUnits, offsetSlope);
        if (ShaderFeatures.gradeMode(state.features()) != ColourGrade.NONE) bound.colourGrade();
        int gamma = ShaderFeatures.gammaMode(state.features());
        if (gamma != GammaCurve.NONE) bound.gamma();
        if (gamma == GammaCurve.READ) bound.imageBelow(target.color);
    }
}
