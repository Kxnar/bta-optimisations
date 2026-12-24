package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlOnVulkan.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.mesh.RendererChoice;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.shader.Shader;
import org.joml.Vector3d;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;

/** Pipelines keyed by the linked stages, target formats, vertex layout and
 * fixed-function state. Geometry, descriptors and constants live in frame order. */
final class DrawPipelines {
    final SceneRecorder stream = new SceneRecorder();
    private final int[] ranges = new int[4];
    final Map<String, Long> categories = new TreeMap<>();
    long set, layout, created;
    /** Largest indexed draw. Vertex numbers have sixteen bits. */
    static final int QUADS = 16384;

    private VulkanDevice.Buffer indices;

    // A linked program normally alternates among very few pipelines.
    // Keep the exact keys with their handles. Hits no longer construct a
    // query key, hash it, or box a handle. The lifetime map owns deletion.
    static final class Variant {
        final PipelineState state;
        final long handle;
        Variant next;

        Variant(PipelineState state, long handle, Variant next) {
            this.state = state;
            this.handle = handle;
            this.next = next;
        }
    }

    long interleaved, constantHits, variantHits;
    private static final boolean FIELDS = !Boolean.getBoolean("btaopt.disable.interleaved");
    private final int[] constantAt = new int[8];
    private final int[] constantBits = new int[32];

    // Identical disabled attributes (typically the live lightmap index) can
    // point at the same immutable range until this submission's fence.
    private int constant(int i) {
        float[] values = constants[i];
        int at = i * 4;
        if (constantAt[i] >= 0
                && constantBits[at] == Float.floatToRawIntBits(values[0])
                && constantBits[at + 1] == Float.floatToRawIntBits(values[1])
                && constantBits[at + 2] == Float.floatToRawIntBits(values[2])
                && constantBits[at + 3] == Float.floatToRawIntBits(values[3])) {
            constantHits++;
            return constantAt[i];
        }
        int dest = constantAt[i] = gpu.reserve(16, 16);
        for (int c = 0; c < 4; c++)
            gpu.slot.arena.mapped.putInt(dest + c * 4, constantBits[at + c] = Float.floatToRawIntBits(values[c]));
        return dest;
    }

    final Map<PipelineKey, Long> pipelines = new HashMap<>();
    // All programs share a compatible push descriptor layout. Keep bindings
    // only inside one command buffer. Retired handles cannot be reused in it.
    private long serial = -1, packetBuffer;
    private final long[] samplerIds = new long[8], views = new long[8], vertices = new long[8];
    private final int[] uniformOffsets = new int[4], vertexOffsets = new int[8], lastViewport = new int[4];
    private int left, bottom, width, height, flip;
    private float biasSlope, biasUnits;
    private boolean indexedBound;
    // Marshaling scratch is read synchronously by vkCmd*. It never backs
    // submitted data, and there is just one command recording owner.
    private final VkRect2D.Buffer clipRect = VkRect2D.calloc(1);

    private void resetBindings() {
        serial = gpu.sent;
        Arrays.fill(views, 0);
        Arrays.fill(vertices, 0);
        Arrays.fill(uniformOffsets, -1);
        Arrays.fill(constantAt, -1);
        lastViewport[2] = width = -1;
        flip = -1;
        biasSlope = Float.NaN;
        indexedBound = false;
        packetBuffer = 0;
        corrected = curved = -1;
        under = 0;
    }

    private static int stride(Attribute attribute) {
        if (attribute.buffer.staticStride > 0) return attribute.buffer.staticStride;
        return attribute.buffer.shadow != null ? (attribute.stride + 3) & -4 : attribute.stride;
    }

    void init() {
        gpu.cleanup.push(clipRect::free);
        stream.init();
        indices = gpu.drawBuffer(QUADS * 12, "btaopt.localIndices");
        var idx = indices.mapped.asShortBuffer();
        for (int i = 0; i < QUADS * 4; i += 4)
            idx.put((short) i)
                    .put((short) (i + 1))
                    .put((short) (i + 2))
                    .put((short) i)
                    .put((short) (i + 2))
                    .put((short) (i + 3));
        gpu.cleanup.push(indices::free);
        try (var stack = MemoryStack.stackPush()) {
            var desc = VkDescriptorSetLayoutBinding.calloc(gpu.local ? 15 : 14, stack);
            if (gpu.local)
                desc.get(14)
                        .binding(14)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT)
                        .descriptorType(VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT);
            desc.get(13)
                    .binding(13)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT | (gpu.probes ? VK_SHADER_STAGE_FRAGMENT_BIT : 0))
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            desc.get(12)
                    .binding(12)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            for (int i = 0; i < 12; i++)
                desc.get(i)
                        .binding(i)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS)
                        .descriptorType(
                                i < 4 ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            var out = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(
                    gpu.dev,
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR)
                            .pBindings(desc),
                    null,
                    out));
            set = out.get(0);
            var create =
                    VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(set));
            if (Swapchain.DIRECT) {
                var range = VkPushConstantRange.calloc(1, stack);
                range.get(0).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).size(80);
                create.pPushConstantRanges(range);
            }
            check(vkCreatePipelineLayout(gpu.dev, create, null, out));
            layout = out.get(0);
            gpu.cleanup.push(() -> {
                vkDestroyPipelineLayout(gpu.dev, layout, null);
                vkDestroyDescriptorSetLayout(gpu.dev, set, null);
            });
            if (gpu.bounds) {
                fill = new ShaderProgram();
                fill.name = "fill";
                fill.modules[0] = ShaderCache.module(stack, FILL_VERTEX, Shaderc.shaderc_vertex_shader, "fill");
                fill.modules[1] = ShaderCache.module(stack, FILL_PIXEL, Shaderc.shaderc_fragment_shader, "fill");
            }
            if (gpu.probes) probe = OcclusionProbe.link(stack);
        }
    }

    /** The pipeline for this state, made now if it is new. */
    private long pipeline(MemoryStack stack, ShaderProgram program, PipelineState state) {
        var key = new PipelineKey(program, state);
        Long known = pipelines.get(key);
        return known != null ? known : build(stack, key);
    }

    private long build(MemoryStack stack, PipelineKey key) {
        long handle = PipelineBuilder.build(stack, key, layout);
        pipelines.put(key, handle);
        created++;
        return handle;
    }

    /** Pipelines that were made in the middle of a frame, and how long that took. */
    long late, lateNs;

    /** Also remembers the pipeline, so that the next session makes it before the first frame. */
    private long buildDuringFrame(MemoryStack stack, PipelineKey key) {
        long from = System.nanoTime(), handle = build(stack, key);
        late++;
        lateNs += System.nanoTime() - from;
        PipelineHistory.add(key);
        if (VulkanDevice.PROFILE || RendererChoice.AUDIT)
            System.out.println("VULKAN_LATE frame=" + swap.presents + " us=" + (System.nanoTime() - from) / 1000 + " "
                    + PipelineHistory.Recipe.of(key));
        return handle;
    }

    // ---- Pipelines that are made before the first frame.

    private void prepare(MemoryStack stack, ShaderProgram program, List<PipelineState> states) {
        if (program == null) return;
        for (var state : states) {
            var key = new PipelineKey(program, state);
            if (!pipelines.containsKey(key)) build(stack, key);
        }
    }

    /** What earlier sessions needed. The driver has most of it on disk. */
    private void prepareRemembered(MemoryStack stack) {
        for (var program : List.copyOf(programs.values())) {
            for (var p = program; p != null; p = p.ground) {
                if (p.modules[1] == 0) continue;
                for (var recipe : PipelineHistory.of(p.identity)) {
                    // One stack frame each, or many of them would fill the stack.
                    try (var s = stack.push()) {
                        prepare(s, p, List.of(recipe.state()));
                    }
                }
            }
        }
    }

    /** BTA's program for this shader, if it is linked and has exactly these vertex attributes. */
    private ShaderProgram linked(Shader shader, int attributes) {
        if (shader == null) return null;
        ShaderProgram program = programs.get(shader.id());
        return program != null && program.modules[0] != 0 && program.attributes == attributes ? program : null;
    }

    /** Makes the pipelines that nearly every session needs while the world opens. */
    void prewarm() {
        if (!Swapchain.DIRECT || screen.z == null) return;
        CloudRenderer.prewarm();
        int color = VK_FORMAT_B8G8R8A8_UNORM, depth = screen.z.format;
        var common = new CommonPipelines(color, depth, GammaCurve.active && GammaCurve.readable);
        try (var stack = MemoryStack.stackPush()) {
            prepareRemembered(stack);
            prepare(stack, fill, List.of(PipelineState.background(color, depth)));
            prepare(stack, probe, List.of(PipelineState.occlusionProbe(color, depth)));
            prepare(
                    stack,
                    terrainProgram(),
                    common.terrain(TerrainShaders.greedyReady(), OpenGlOnVulkan.ground.atlasMips()));
            prepare(stack, CloudRenderer.layer, common.clouds());
            prepare(stack, CloudRenderer.walls, common.clouds());
            prepare(stack, linked(Shaders.COLOR_WORLD, 0b11011), common.sky());
            var lines = linked(Shaders.LINES, 0b11);
            boolean hasGeometryStage = lines != null && lines.modules[2] != 0;
            if (hasGeometryStage) prepare(stack, lines, common.lines());
            prepare(stack, linked(Shaders.ENTITY, 0b1111), common.entities());
            prepare(stack, linked(Shaders.PARTICLE, 0b1111111), common.particles());
            prepare(stack, linked(Shaders.WORLD, 0b11111), common.world());
            prepare(stack, linked(Shaders.ITEM, 0b11111), common.items());
            prepare(stack, linked(Shaders.INTERFACE, 0b111), common.interfaceElements());
        }
    }

    /** Our own terrain shader, or null while BTA's is not linked or a texture pack has replaced it. */
    private static ShaderProgram terrainProgram() {
        for (var program : programs.values()) if (program.ground != null) return program.ground;
        return null;
    }

    void drop(ShaderProgram program) {
        pipelines.entrySet().removeIf(entry -> {
            if (program != null
                    && entry.getKey().shader() != program
                    && entry.getKey().shader() != program.ground) return false;
            entry.getKey().shader().variants = null;
            long handle = entry.getValue();
            gpu.slot.retired.add(() -> vkDestroyPipeline(gpu.dev, handle, null));
            return true;
        });
    }

    void close() {
        drop(null);
        if (fill != null) fill.release();
        if (probe != null) probe.release();
    }

    private boolean active(Target target) {
        return gpu.rendering && target.rgba == gpu.color && target.z == gpu.depth;
    }

    void begin(MemoryStack stack, Target target, int clear) {
        if (active(target)) return;
        gpu.endPass();
        gpu.finishUploads();
        gpu.color = target.rgba;
        gpu.depth = target.z;
        VulkanTexture main = target.rgba != null ? target.rgba : target.z;
        var info = VkRenderingInfo.calloc(stack).sType$Default().layerCount(1);
        info.renderArea().extent().set(main.w, main.h);
        if (target.rgba != null) {
            var color = VkRenderingAttachmentInfo.calloc(1, stack);
            attach(
                    target.rgba,
                    color.get(0),
                    curved(target) ? GammaCurve.LAYOUT : VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            target.rgba.cover = null;
            if ((clear & UNDEFINED) != 0) color.get(0).loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE);
            if ((clear & GL_COLOR_BUFFER_BIT) != 0)
                paint(
                        target,
                        color.get(0)
                                .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                                .clearValue()
                                .color());
            info.pColorAttachments(color);
        }
        if (target.z != null) {
            var depth = VkRenderingAttachmentInfo.calloc(stack);
            attach(target.z, depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            if ((clear & GL_DEPTH_BUFFER_BIT) != 0)
                depth.loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                        .clearValue()
                        .depthStencil()
                        .depth(clearZ);
            info.pDepthAttachment(depth);
        }
        settle();
        vkCmdBeginRendering(gpu.cmd, info);
        gpu.rendering = true;
    }

    // ---- The background, drawn after what covers it. See BackgroundLastMixin.

    private static final int UNDEFINED = 1;
    private final Target canvas = new Target();
    private final float[] ground = new float[4];
    /** Whether the background is still to be drawn, and whether draws belong to it. */
    private boolean waiting, aside;

    private ShaderProgram fill, probe;

    /** Clears the world's image as BTA does, except that its colour waits for {@link #finishBackground}. */
    void beginBackground() {
        var f = target(write);
        if (PictureComparison.withoutShortcuts()
                || !gpu.bounds
                || waiting
                || scissors
                || active(f)
                || !writeDepth
                || f.z == null
                || f.rgba == null
                || mask != 15
                || clearZ != 1) {
            clear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            return;
        }
        try (var stack = MemoryStack.stackPush()) {
            begin(stack, f, UNDEFINED | GL_DEPTH_BUFFER_BIT);
            var c = VkClearColorValue.calloc(stack);
            paint(f, c);
            for (int i = 0; i < 4; i++) ground[i] = c.float32(i);
        }
        canvas.rgba = f.rgba;
        canvas.z = f.z;
        waiting = true;
    }

    /** Whether draws belong to the background. They keep their order among themselves. */
    void setAside(boolean on) {
        if (!waiting || on == aside) return;
        aside = on;
        stream.setAside(on);
        // Neither part may rely on what the other one left bound.
        resetBindings();
        gpu.lastPipeline = 0;
    }

    boolean isAside() {
        return aside;
    }

    /** Fills in the background wherever nothing has been drawn. */
    void finishBackground() {
        if (!waiting) return;
        if (PROFILE) FrameTimes.enter("sky");
        setAside(false);
        waiting = false;
        try (var stack = MemoryStack.stackPush()) {
            begin(stack, canvas, 0);
            if (fill == null) {
                fill = new ShaderProgram();
                fill.name = "fill";
                fill.modules[0] = ShaderCache.module(stack, FILL_VERTEX, Shaderc.shaderc_vertex_shader, "fill");
                fill.modules[1] = ShaderCache.module(stack, FILL_PIXEL, Shaderc.shaderc_fragment_shader, "fill");
            }
            long handle = pipeline(stack, fill, PipelineState.background(canvas.rgba.format, canvas.z.format));
            stream.viewport(new int[] {0, 0, canvas.rgba.w, canvas.rgba.h}, 0, false);
            stream.scissor(0, 0, canvas.rgba.w, canvas.rgba.h);
            stream.fill(handle, ground);
            stream.splice();
        }
        resetBindings();
        gpu.lastPipeline = 0;
    }

    private static final String FILL_VERTEX = """
        #version 450
        void main() { gl_Position=vec4(vec2(gl_VertexIndex&1,gl_VertexIndex>>1)*4.0-1.0,0.0,1.0); }
        """;
    private static final String FILL_PIXEL = """
        #version 450
        layout(push_constant) uniform Fill { layout(offset=64) vec4 colour; };
        layout(location=0) out vec4 result;
        void main() { result=colour; }
        """;

    private static boolean curved(Target target) {
        return GammaCurve.active && target.rgba != null && target.rgba.surface;
    }

    private static void paint(Target target, VkClearColorValue out) {
        boolean map = graded(target);
        out.float32(0, map ? ColourGrade.map(0, red, green, blue) : red)
                .float32(1, map ? ColourGrade.map(1, red, green, blue) : green)
                .float32(2, map ? ColourGrade.map(2, red, green, blue) : blue)
                .float32(3, alpha);
        if (curved(target)) for (int i = 0; i < 3; i++) out.float32(i, GammaCurve.map(out.float32(i)));
    }

    void attach(VulkanTexture texture, VkRenderingAttachmentInfo a, int layout) {
        if (texture.layout == layout) gpu.barrier(texture.id, texture.aspect, 0, 1, layout, layout);
        else texture.layout(layout);
        a.sType$Default()
                .imageView(texture.target)
                .imageLayout(layout)
                .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
    }

    boolean bounds(VkRect2D rect, Target target) {
        var image = target.rgba != null ? target.rgba : target.z;
        int x = 0, y = 0, w = image.w, h = image.h;
        if (scissors) {
            x = Math.max(0, clip[0]);
            y = Math.max(0, clip[1]);
            w = Math.min(w, clip[0] + clip[2]) - x;
            h = Math.min(h, clip[1] + clip[3]) - y;
        }
        if (w <= 0 || h <= 0) return false;
        rect.offset().set(x, image.surface ? image.h - h - y : y);
        rect.extent().set(w, h);
        return true;
    }

    void clear(int bits) {
        var f = target(write);
        if (!writeDepth || f.z == null) bits &= ~GL_DEPTH_BUFFER_BIT;
        if (mask == 0 || f.rgba == null) bits &= ~16384;
        if ((bits & (GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT)) == 0) return;
        try (var stack = MemoryStack.stackPush()) {
            if (!scissors && !active(f)) {
                begin(stack, f, bits);
                return;
            }
            var rect = VkRect2D.calloc(stack);
            if (!bounds(rect, f)) return;
            var colour = VkClearColorValue.calloc(stack);
            paint(f, colour);
            begin(stack, f, 0);
            stream.clear(
                    ((bits & GL_COLOR_BUFFER_BIT) != 0 ? VK_IMAGE_ASPECT_COLOR_BIT : 0)
                            | ((bits & GL_DEPTH_BUFFER_BIT) != 0 ? VK_IMAGE_ASPECT_DEPTH_BIT : 0),
                    colour,
                    clearZ,
                    rect);
        }
    }

    /** @param storage terrain buffer that the shader reads, or 0 */
    private void descriptors(ShaderProgram program, Target target, long storage) {
        int changed = 0;
        for (int i = 0; i < 4; i++) {
            if (i != 0 && !program.blocks[i - 1]) continue;
            int size = program.bytes, off;
            if (i == 0) {
                off = program.parameters();
            } else {
                int slot = program.bindings[i - 1];
                Data data = blocks[slot];
                if (data == null || data.shadow == null)
                    throw new IllegalStateException("unbound " + ShaderProgram.BLOCKS[i - 1]);
                size = blockSizes[slot];
                off = data.expose(blockAt[slot], size, 0);
            }
            // Allocations are immutable and uniquely identified by offset
            // until the slot is submitted. A changed size gets a new offset.
            if (uniformOffsets[i] == off && ranges[i] == size) continue;
            ranges[i] = size;
            uniformOffsets[i] = off;
            changed |= 1 << i;
        }
        for (int i = 0; i < program.samplers; i++) {
            VulkanTexture image = images.get(textures[program.units[i]]);
            if (image == null || image.id == 0 || image == target.rgba || image == target.z) image = white;
            image.layout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            long sampler = image.sampler();
            if (samplerIds[i] == sampler && views[i] == image.view) continue;
            views[i] = image.view;
            samplerIds[i] = sampler;
            changed |= 16 << i;
        }
        if (storage != 0 && packetBuffer != storage) {
            packetBuffer = storage;
            changed |= 1 << 12;
        }
        if (changed != 0) stream.descriptors(changed, uniformOffsets, ranges, views, samplerIds, packetBuffer);
    }

    private void dynamicState(VkRect2D.Buffer scissor, int surfaceHeight) {
        if (flip != surfaceHeight || !Arrays.equals(lastViewport, viewport)) {
            stream.viewport(viewport, surfaceHeight, Swapchain.DIRECT && flip != surfaceHeight);
            System.arraycopy(viewport, 0, lastViewport, 0, 4);
            flip = surfaceHeight;
        }
        var rect = scissor.get(0);
        int x = rect.offset().x(),
                y = rect.offset().y(),
                w = rect.extent().width(),
                h = rect.extent().height();
        if (width != w || height != h || left != x || bottom != y) {
            stream.scissor(x, y, w, h);
            left = x;
            bottom = y;
            width = w;
            height = h;
        }
        if (biasUnits != constant || biasSlope != slope) {
            stream.bias(constant, slope);
            biasUnits = constant;
            biasSlope = slope;
        }
    }

    long layoutHits, layoutMisses;

    // A buffer can be orphaned or frozen without another attribute-pointer
    // call. Validate the effective stride and charge the live size every time.
    private int inputs(Mesh mesh, ShaderProgram program) {
        if (!mesh.valid || mesh.attributes != program.attributes || mesh.terrain != program.terrain)
            return describe(mesh, program);
        int required = 0;
        for (int mask = mesh.sources; mask != 0; mask &= mask - 1) {
            int i = Integer.numberOfTrailingZeros(mask);
            Attribute attribute = mesh.input[i];
            if (!attribute.enabled) continue;
            Data data = attribute.buffer;
            if (data.staticStride < 0 || stride(attribute) != ((mesh.strides >>> (i * 8)) & 127))
                return describe(mesh, program);
            if (data.shadow != null)
                required += ((data.size + attribute.stride - 1) / attribute.stride) * stride(attribute) + 16;
        }
        layoutHits++;
        return required;
    }

    private int describe(Mesh mesh, ShaderProgram program) {
        long formats = 0, strides = 0, fields = 0;
        Attribute base = null;
        int required = 0, sources = program.attributes & 255;
        mesh.valid = false;
        for (int i = 0; i < 8; i++)
            if ((program.attributes & (1 << i)) != 0) {
                Attribute attribute = mesh.input[i];
                formats |= (long) PipelineBuilder.vertexFormat(attribute) << (i * 8);
                if (!attribute.enabled) {
                    base = null;
                    continue;
                }
                if (attribute.buffer.staticStride < 0) freeze(attribute.buffer, attribute.stride);
                need(attribute.stride < 128 && attribute.divisor <= 1, "vertex layout");
                int step = stride(attribute);
                strides |= (long) (step | attribute.divisor << 7) << (i * 8);
                int delta = base == null ? 0 : attribute.offset - base.offset;
                if (FIELDS
                        && !program.terrain
                        && delta > 0
                        && delta < step
                        && attribute.buffer == base.buffer
                        && attribute.stride == base.stride
                        && attribute.divisor == base.divisor) {
                    fields |= (long) delta << (i * 8);
                    sources &= ~(1 << i);
                } else {
                    base = attribute;
                    if (attribute.buffer.shadow != null)
                        required += ((attribute.buffer.size + attribute.stride - 1) / attribute.stride) * step + 16;
                }
            }
        mesh.formats = formats;
        mesh.strides = strides;
        mesh.fields = fields;
        mesh.sources = sources;
        mesh.attributes = program.attributes;
        mesh.terrain = program.terrain;
        mesh.valid = true;
        layoutMisses++;
        return required;
    }

    private void bind(Mesh mesh) {
        // Bind adjacent changed attributes in one native call. Preserve
        // gaps: disabled locations may retain bindings from another VAO.
        int changed = 0;
        Data last = null;
        int mapped = 0;
        if (mesh.fields != 0) interleaved++;
        for (int mask = mesh.sources; mask != 0; mask &= mask - 1) {
            int i = Integer.numberOfTrailingZeros(mask);
            var attribute = mesh.input[i];
            long id = gpu.slot.arena.id;
            int at = 0;
            if (attribute.enabled) {
                Data data = attribute.buffer;
                if (data.shadow != null) {
                    if (data != last) {
                        mapped = data.expose(0, data.size, attribute.stride);
                        last = data;
                    }
                    at = mapped;
                } else id = data.storage.id;
                at += attribute.offset;
            } else {
                at = constant(i);
            }
            if (vertices[i] != id || vertexOffsets[i] != at) {
                changed |= 1 << i;
                vertices[i] = id;
                vertexOffsets[i] = at;
            }
        }
        while (changed != 0) {
            int first = Integer.numberOfTrailingZeros(changed);
            int end = first + Integer.numberOfTrailingZeros(~(changed >>> first));
            stream.vertices(first, end, vertices, vertexOffsets);
            changed &= -1 << end;
        }
    }

    private void prepare(
            MemoryStack stack,
            ShaderProgram program,
            Target target,
            int mode,
            Mesh mesh,
            long storage,
            int start,
            int count,
            int instances) {
        prepare(stack, program, target, mode, mesh, storage, start, count, instances, 0);
    }

    /** Pipeline for the current state, with every other binding made. Nothing may flush uploads after this. */
    private void prepare(
            MemoryStack stack,
            ShaderProgram program,
            Target target,
            int mode,
            Mesh mesh,
            long storage,
            int start,
            int count,
            int instances,
            int terrainFeatures) {
        int surfaceHeight = target.rgba != null && target.rgba.surface ? target.rgba.h : 0;
        boolean depth = test && target.z != null, pulled = storage != 0;
        long formats = pulled ? 0 : mesh.formats,
                strides = pulled ? 0 : mesh.strides,
                fields = pulled ? 0 : mesh.fields;
        int color = target.rgba == null ? 0 : target.rgba.format, depthFormat = target.z == null ? 0 : target.z.format;
        int topology = mode >= 3 ? mode - 1 : mode,
                culling = cull ? face : 0,
                winding = surfaceHeight == 0 ? front : front ^ 1;
        int depthTest = depth ? compare - GL_NEVER : PipelineState.NO_DEPTH_TEST;
        int from = blend ? src : PipelineState.NO_BLENDING, to = blend ? dst : PipelineState.NO_BLENDING;
        if (logic && gpu.logic) {
            from = PipelineState.LOGIC_OPERATION + operation;
            to = PipelineState.NO_BLENDING;
        }
        boolean writeZ = depth && writeDepth;
        int features = graded(target) ? ColourGrade.mode(blend, src, dst) : ColourGrade.NONE, curve = GammaCurve.NONE;
        if (curved(target) && (mask & 7) != 0) {
            if (program.pixels == null || logic && gpu.logic || (src | dst) >> 10 != 0)
                GammaCurve.overlap(program.name + " " + src + " " + dst);
            else if (!blend || GammaCurve.sharp(program, mesh, start, count, instances)) curve = GammaCurve.PLAIN;
            else {
                curve = GammaCurve.READ;
                GammaCurve.read(program, instances > 1 || count > 6);
                // Without any effect on colour or depth.
                if (!writeZ && src == GL_SRC_ALPHA && (dst == GL_ONE_MINUS_SRC_ALPHA || dst == GL_ONE))
                    features |= ShaderFeatures.SKIP_INVISIBLE;
            }
            features |= ShaderFeatures.gamma(curve);
        }
        features |= terrainFeatures;
        Variant hit = program.variants, prior = null;
        while (hit != null) {
            var state = hit.state;
            if (state.colorFormat() == color
                    && state.depthFormat() == depthFormat
                    && state.topology() == topology
                    && state.cullFace() == culling
                    && state.frontFace() == winding
                    && state.depthCompare() == depthTest
                    && state.depthWrite() == writeZ
                    && state.colorMask() == mask
                    && state.blendSource() == from
                    && state.blendDestination() == to
                    && state.depthBias() == offset
                    && state.vertexFormats() == formats
                    && state.vertexStrides() == strides
                    && state.pullsVertices() == pulled
                    && state.vertexOffsets() == fields
                    && state.features() == features
                    && state.onlyBackground() == aside) break;
            prior = hit;
            hit = hit.next;
        }
        if (hit == null) {
            var state = new PipelineState(
                    color,
                    depthFormat,
                    topology,
                    culling,
                    winding,
                    depthTest,
                    writeZ,
                    mask,
                    from,
                    to,
                    offset,
                    formats,
                    strides,
                    pulled,
                    fields,
                    features,
                    aside);
            var key = new PipelineKey(program, state);
            Long existing = pipelines.get(key);
            long handle = existing != null ? existing : buildDuringFrame(stack, key);
            program.variants = hit = new Variant(state, handle, program.variants);
        } else if (prior != null) {
            variantHits++;
            prior.next = hit.next;
            hit.next = program.variants;
            program.variants = hit;
        }
        descriptors(program, target, storage);
        begin(stack, target, 0);
        if (hit.handle != gpu.lastPipeline) {
            stream.pipeline(hit.handle);
            gpu.lastPipeline = hit.handle;
        }
        dynamicState(clipRect, surfaceHeight);
        if (ShaderFeatures.gradeMode(features) != ColourGrade.NONE && corrected != ColourGrade.version) {
            corrected = ColourGrade.version;
            stream.grade(ColourGrade.rows);
        }
        if (curve == GammaCurve.NONE) return;
        if (curved != GammaCurve.version) {
            curved = GammaCurve.version;
            stream.curve(GammaCurve.power);
        }
        if (curve == GammaCurve.READ) {
            stream.under(under == target.rgba.target ? 0 : target.rgba.target);
            under = target.rgba.target;
        }
    }

    private int corrected = -1, curved = -1;
    private long under;

    private void room(ShaderProgram program, int required) {
        required += program.bytes + 4 * gpu.alignment + 256;
        for (int i = 0; i < program.blocks.length; i++)
            if (program.blocks[i]) required += blockSizes[program.bindings[i]];
        need(required <= gpu.slot.arena.mapped.capacity() - VulkanDevice.START, "draw exceeds upload ring");
        if (required + gpu.slot.used > gpu.slot.arena.mapped.capacity()) gpu.flushUploads();
        if (gpu.sent != serial) resetBindings();
    }

    private void issued(ShaderProgram program, int n) {
        if (VulkanDevice.PROFILE) {
            categories.merge(program.name, 1L, Long::sum);
        }
        draws++;
        if (program.pulled != 0 && terrain++ == 0) {
            first = swap.presents;
            System.out.println("VULKAN_TERRAIN first=" + first + " commands=" + n + " shader=" + program.name);
        }
    }

    void draw(int mode, int start, int count, int instances) {
        var p = programs.get(program);
        need(p != null, "draw without shader");
        Target f = target(write);
        if (viewport[2] <= 0 || viewport[3] <= 0) return;
        try (var stack = MemoryStack.stackPush()) {
            if (!bounds(clipRect.get(0), f)) return;
            Mesh mesh = meshes.get(array);
            int step = GammaCurve.active && blend && mode == 4 && instances == 1 && curved(f)
                    ? GammaCurve.step(p, mesh, start, count)
                    : count;
            for (int end = start + count; start < end; start += step) {
                room(p, inputs(mesh, p));
                prepare(stack, p, f, mode, mesh, 0, start, step, instances);
                bind(mesh);
                stream.draw(step, instances, start, !p.vertexIdentity);
                issued(p, 0);
            }
        }
    }

    /**
     * Terrain packets with the current program, which has to be BTA's terrain shader.
     * @param list indexed indirect commands, five words each
     */
    void terrain(long buffer, int[] list, int n) {
        var p = programs.get(program);
        need(p != null && p.pulled != 0, "terrain without its shader");
        packets(p, buffer, list, n, -1);
    }

    /** The program that replaces BTA's terrain shader with all it needs, or null if that has to be used. */
    private ShaderProgram quick(Vector3d camera) {
        var p = programs.get(program);
        if (p == null || p.ground == null) return null;
        var f = target(write);
        return TerrainShaders.fill(p, p.ground, f.rgba != null && f.rgba.surface ? f.rgba.h : 0, camera)
                ? p.ground
                : null;
    }

    private void bindIndices() {
        if (indexedBound) return;
        stream.index(indices.id);
        indexedBound = true;
    }

    private static int quadFlagFeatures() {
        return OpenGlOnVulkan.ground.flagsValid() ? ShaderFeatures.QUAD_FLAGS : 0;
    }

    private static int mergedQuadFeatures() {
        if (!OpenGlOnVulkan.ground.greedy()) return 0;
        return ShaderFeatures.MERGED_QUADS | (OpenGlOnVulkan.ground.atlasMips() ? ShaderFeatures.ATLAS_MIPMAPS : 0);
    }

    /** A pass that {@link TerrainRenderer#record} fills in later. */
    boolean ground(int kind, Vector3d camera) {
        var p = quick(camera);
        if (p == null) return false;
        Target f = target(write);
        try (var stack = MemoryStack.stackPush()) {
            if (viewport[2] <= 0 || viewport[3] <= 0 || !bounds(clipRect.get(0), f)) return false;
            room(p, 16);
            // The second pass can come after an early submission, when nothing is left to record.
            if (kind == 0 || OpenGlOnVulkan.ground.which != gpu.frame()) OpenGlOnVulkan.ground.claim();
            if (kind == 0) {
                var light = GammaCurve.image(programs.get(program), "lighttex");
                boolean isWhole = OpenGlOnVulkan.ground.whole(light);
                int merged = mergedQuadFeatures();
                int features = quadFlagFeatures()
                        | (isWhole ? ShaderFeatures.ALPHA_FROM_TEXTURE : 0)
                        | ShaderFeatures.currentLighting();
                prepare(stack, p, f, GL_TRIANGLES, null, OpenGlOnVulkan.ground.buffer(), 0, QUADS, 1, features);
                bindIndices();
                if (probe == null && gpu.probes) probe = OcclusionProbe.link(stack);
                long probing = 0;
                if (gpu.probes && f.rgba != null && f.z != null && test && writeDepth && compare == GL_LEQUAL)
                    probing = pipeline(stack, probe, PipelineState.occlusionProbe(f.rgba.format, f.z.format));
                // The same state for quads that may have holes, may be merged, and have no holes at all.
                var state = p.variants.state;
                long cut = gpu.lastPipeline;
                long mergedCut = merged == 0 ? cut : pipeline(stack, p, state.withFeatures(merged));
                long whole =
                        isWhole ? pipeline(stack, p, state.withFeatures(merged | ShaderFeatures.NO_HOLES)) : mergedCut;
                OpenGlOnVulkan.ground.target(f, cut, whole, mergedCut, probing);
            } else {
                int features = quadFlagFeatures() | mergedQuadFeatures() | ShaderFeatures.currentLighting();
                prepare(stack, p, f, GL_TRIANGLES, null, OpenGlOnVulkan.ground.buffer(), 0, QUADS, 1, features);
                bindIndices();
            }
            issued(p, 0);
            stream.ground(kind);
            return true;
        }
    }

    /** The given commands at once with the quick program, if it applies. */
    boolean packets(int[] list, int n, Vector3d camera) {
        var program = quick(camera);
        if (program == null) return false;
        Target f = target(write);
        if (n == 0 || viewport[2] <= 0 || viewport[3] <= 0) return true;
        try (var stack = MemoryStack.stackPush()) {
            if (!bounds(clipRect.get(0), f)) return true;
            room(program, n * 20 + 16);
            prepare(stack, program, f, 4, null, OpenGlOnVulkan.ground.buffer(), 0, QUADS, 1);
            if (OpenGlOnVulkan.ground.greedy()) {
                long merged = pipeline(
                        stack,
                        program,
                        program.variants.state.withFeatures(mergedQuadFeatures() | ShaderFeatures.currentLighting()));
                if (merged != gpu.lastPipeline) {
                    stream.pipeline(merged);
                    gpu.lastPipeline = merged;
                }
            }
            bindIndices();
            int at = gpu.reserve(n * 20, 16);
            gpu.slot
                    .arena
                    .mapped
                    .position(at)
                    .slice()
                    .order(ByteOrder.nativeOrder())
                    .asIntBuffer()
                    .put(list, 0, n * 5);
            gpu.slot.arena.mapped.clear();
            stream.terrain(at, n);
            issued(program, n);
        }
        return true;
    }

    /**
     * Indexed quads with any program that has a stage for them.
     * @param at where an earlier call in this submission left the same list, or -1
     * @return where the list is now
     */
    int packets(ShaderProgram program, long buffer, int[] list, int n, int at) {
        Target f = target(write);
        if (n == 0 || viewport[2] <= 0 || viewport[3] <= 0) return at;
        try (var stack = MemoryStack.stackPush()) {
            if (!bounds(clipRect.get(0), f)) return at;
            long sent = gpu.sent;
            room(program, n * 20 + 16);
            if (sent != gpu.sent) at = -1;
            prepare(stack, program, f, 4, null, buffer, 0, QUADS, 1);
            bindIndices();
            if (at < 0) {
                at = gpu.reserve(n * 20, 16);
                gpu.slot
                        .arena
                        .mapped
                        .position(at)
                        .slice()
                        .order(ByteOrder.nativeOrder())
                        .asIntBuffer()
                        .put(list, 0, n * 5);
                gpu.slot.arena.mapped.clear();
            }
            stream.terrain(at, n);
            issued(program, n);
            return at;
        }
    }
}
