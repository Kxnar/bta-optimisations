package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlOnVulkan.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.*;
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
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportDepthClipControlCreateInfoEXT;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkSpecializationInfo;
import org.lwjgl.vulkan.VkSpecializationMapEntry;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;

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

    record Key(
            ShaderProgram shader,
            int color,
            int depth,
            int mode,
            int face,
            int front,
            int compare,
            boolean writeZ,
            int mask,
            int src,
            int dst,
            boolean offset,
            long formats,
            long strides,
            boolean pulled,
            boolean neutral,
            long fields,
            int grade,
            boolean behind) {}
    // A linked program normally alternates among very few pipelines.
    // Keep the exact keys with their handles. Hits no longer construct a
    // query key, hash it, or box a handle. The lifetime map owns deletion.
    static final class Variant {
        final Key key;
        final long handle;
        Variant next;

        Variant(Key key, long handle, Variant next) {
            this.key = key;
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

    final Map<Key, Long> pipelines = new HashMap<>();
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

    private static int stride(Attribute a) {
        if (a.buffer.staticStride > 0) return a.buffer.staticStride;
        return a.buffer.shadow != null ? (a.stride + 3) & -4 : a.stride;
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
        try (var s = MemoryStack.stackPush()) {
            var desc = VkDescriptorSetLayoutBinding.calloc(gpu.local ? 15 : 14, s);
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
            var out = s.mallocLong(1);
            check(vkCreateDescriptorSetLayout(
                    gpu.dev,
                    VkDescriptorSetLayoutCreateInfo.calloc(s)
                            .sType$Default()
                            .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR)
                            .pBindings(desc),
                    null,
                    out));
            set = out.get(0);
            var create = VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(set));
            if (Swapchain.DIRECT) {
                var range = VkPushConstantRange.calloc(1, s);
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
                fill.modules[0] = ShaderCache.module(s, FILL_VERTEX, Shaderc.shaderc_vertex_shader, "fill");
                fill.modules[1] = ShaderCache.module(s, FILL_PIXEL, Shaderc.shaderc_fragment_shader, "fill");
            }
            if (gpu.probes) probe = OcclusionProbe.link(s);
        }
    }

    private void warm(MemoryStack s, Key key) {
        if (!pipelines.containsKey(key)) build(s, key, key.shader());
    }

    /** What earlier sessions needed. The driver has most of it on disk. */
    private void remembered(MemoryStack s) {
        for (var p : List.copyOf(programs.values()))
            for (var q = p; q != null; q = q.ground)
                if (q.modules[1] != 0)
                    for (var recipe : PipelineHistory.of(q.identity)) {
                        s.push();
                        try {
                            warm(s, recipe.with(q));
                        } finally {
                            s.pop();
                        }
                    }
    }

    /** Pipelines that were made in the middle of a frame, and how long that took. */
    long late, lateNs;

    private long build(MemoryStack s, Key key) {
        long from = System.nanoTime(), handle = build(s, key, key.shader());
        late++;
        lateNs += System.nanoTime() - from;
        PipelineHistory.add(key);
        if (VulkanDevice.PROFILE || RendererChoice.AUDIT)
            System.out.println("VULKAN_LATE frame=" + swap.presents + " us=" + (System.nanoTime() - from) / 1000 + " "
                    + PipelineHistory.Recipe.of(key));
        return handle;
    }

    private ShaderProgram shader(Shader shader, int attr) {
        if (shader == null) return null;
        ShaderProgram p = programs.get(shader.id());
        return p != null && p.modules[0] != 0 && p.attributes == attr ? p : null;
    }

    /** Pre-build the common gameplay pipelines during world open instead of frame 0 or mid-flight. */
    void prewarm() {
        if (!Swapchain.DIRECT || screen.z == null) return;
        CloudRenderer.prewarm();
        int colorFmt = VK_FORMAT_B8G8R8A8_UNORM, depthFmt = screen.z.format;
        int plainCurve = GammaCurve.active && GammaCurve.readable ? GammaCurve.PLAIN << 2 : 0;
        int readCurve = GammaCurve.active && GammaCurve.readable ? GammaCurve.READ << 2 : 0;
        int baseGrade = ColourGrade.FULL | plainCurve;
        int blendGrade = ColourGrade.FULL | readCurve;
        try (var s = MemoryStack.stackPush()) {
            remembered(s);
            if (fill != null)
                warm(
                        s,
                        new Key(
                                fill, colorFmt, depthFmt, 3, 0, 0, -1, false, 15, -1, -1, false, 0, 0, false, false, 0,
                                0, true));
            if (probe != null)
                warm(
                        s,
                        new Key(
                                probe, colorFmt, depthFmt, 3, 0, 0, 3, false, 0, -1, -1, false, 0, 0, false, false, 0,
                                0, false));
            ShaderProgram g = null;
            for (var p : programs.values())
                if (p.ground != null) {
                    g = p.ground;
                    break;
                }
            if (g != null) {
                int mips = OpenGlOnVulkan.ground.atlasMips() ? MIPS : 0;
                int tiled = TerrainShaders.greedyReady() ? TILED | mips : 0;
                int extra = FAST | EARLY | FULL_LIGHT;
                for (int gr :
                        new int[] {baseGrade | extra, baseGrade | extra | tiled, baseGrade | WHOLE | extra | tiled})
                    warm(
                            s,
                            new Key(
                                    g, colorFmt, depthFmt, 3, 1029, 2304, 3, true, 15, -1, -1, false, 0, 0, true, false,
                                    0, gr, false));
                int wExtra = FAST | tiled | FULL_LIGHT;
                warm(
                        s,
                        new Key(
                                g,
                                colorFmt,
                                depthFmt,
                                3,
                                0,
                                2304,
                                3,
                                true,
                                0,
                                770,
                                771,
                                false,
                                0,
                                0,
                                true,
                                false,
                                0,
                                baseGrade | wExtra,
                                false));
                warm(
                        s,
                        new Key(
                                g,
                                colorFmt,
                                depthFmt,
                                3,
                                0,
                                2304,
                                3,
                                true,
                                15,
                                770,
                                771,
                                false,
                                0,
                                0,
                                true,
                                false,
                                0,
                                blendGrade | wExtra,
                                false));
            }
            for (var cp : new ShaderProgram[] {CloudRenderer.layer, CloudRenderer.walls})
                if (cp != null)
                    warm(
                            s,
                            new Key(
                                    cp,
                                    colorFmt,
                                    depthFmt,
                                    3,
                                    0,
                                    2304,
                                    3,
                                    true,
                                    15,
                                    770,
                                    771,
                                    false,
                                    0,
                                    0,
                                    true,
                                    false,
                                    0,
                                    blendGrade,
                                    false));
            var sky = shader(Shaders.COLOR_WORLD, 0x1b);
            if (sky != null)
                warm(
                        s,
                        new Key(
                                sky,
                                colorFmt,
                                depthFmt,
                                3,
                                1029,
                                2304,
                                3,
                                false,
                                15,
                                -1,
                                -1,
                                false,
                                0x6d6d006d6aL,
                                0xcL,
                                false,
                                false,
                                0L,
                                baseGrade,
                                true));
            var lines = shader(Shaders.LINES, 0x3);
            if (lines != null && lines.modules[2] != 0) {
                warm(
                        s,
                        new Key(
                                lines, colorFmt, depthFmt, 1, 1029, 2304, 3, false, 15, 770, 771, false, 0x6d6aL, 0xcL,
                                false, false, 0L, baseGrade, false));
                warm(
                        s,
                        new Key(
                                lines, colorFmt, depthFmt, 2, 1029, 2304, 3, false, 15, 770, 771, false, 0x6d6aL, 0xcL,
                                false, false, 0L, baseGrade, false));
            }
            var entity = shader(Shaders.ENTITY, 0xf);
            if (entity != null) {
                warm(
                        s,
                        new Key(
                                entity,
                                colorFmt,
                                depthFmt,
                                3,
                                1029,
                                2304,
                                1,
                                true,
                                15,
                                770,
                                771,
                                false,
                                0x6426676aL,
                                0x1c1c1c1cL,
                                false,
                                false,
                                0x18140c00L,
                                blendGrade,
                                false));
                warm(
                        s,
                        new Key(
                                entity,
                                colorFmt,
                                depthFmt,
                                3,
                                0,
                                2304,
                                3,
                                true,
                                15,
                                770,
                                771,
                                false,
                                0x6426676aL,
                                0x1c1c1c1cL,
                                false,
                                false,
                                0x18140c00L,
                                blendGrade,
                                false));
            }
            var particle = shader(Shaders.PARTICLE, 0x7f);
            if (particle != null)
                warm(
                        s,
                        new Key(
                                particle,
                                colorFmt,
                                depthFmt,
                                4,
                                1029,
                                2304,
                                1,
                                true,
                                15,
                                770,
                                771,
                                false,
                                0x0b676725646a67L,
                                0xa8a8a8a8a8a808L,
                                false,
                                false,
                                0x241c14100c0000L,
                                baseGrade,
                                false));
            var world = shader(Shaders.WORLD, 0x1f);
            if (world != null) {
                int sunGrade = ColourGrade.LINEAR | (GammaCurve.active && GammaCurve.readable ? SKIP | readCurve : 0);
                warm(
                        s,
                        new Key(
                                world,
                                colorFmt,
                                depthFmt,
                                3,
                                1029,
                                2304,
                                3,
                                false,
                                15,
                                770,
                                1,
                                false,
                                0x6d6d676d6aL,
                                0x140014L,
                                false,
                                false,
                                0L,
                                sunGrade,
                                true));
                warm(
                        s,
                        new Key(
                                world,
                                colorFmt,
                                depthFmt,
                                3,
                                0,
                                2304,
                                3,
                                true,
                                15,
                                -1,
                                -1,
                                false,
                                0x6d6d676d6aL,
                                0x140014L,
                                false,
                                false,
                                0L,
                                baseGrade,
                                false));
                warm(
                        s,
                        new Key(
                                world,
                                colorFmt,
                                depthFmt,
                                3,
                                0,
                                2304,
                                3,
                                true,
                                15,
                                770,
                                771,
                                false,
                                0x260b67256aL,
                                0x1c1c1c1c1cL,
                                false,
                                false,
                                0x1918100c00L,
                                blendGrade,
                                false));
            }
            var item = shader(Shaders.ITEM, 0x1f);
            if (item != null)
                warm(
                        s,
                        new Key(
                                item,
                                colorFmt,
                                depthFmt,
                                3,
                                1029,
                                2304,
                                3,
                                true,
                                15,
                                770,
                                771,
                                false,
                                0x260b67256aL,
                                0x1c1c1c1c1cL,
                                false,
                                false,
                                0x1918100c00L,
                                0,
                                false));
            var ui = shader(Shaders.INTERFACE, 0x7);
            if (ui != null) {
                warm(
                        s,
                        new Key(
                                ui, colorFmt, depthFmt, 3, 0, 2304, -1, false, 15, 0, 769, false, 0x676d6aL, 0x140014L,
                                false, false, 0L, 0, false));
                warm(
                        s,
                        new Key(
                                ui, colorFmt, depthFmt, 3, 0, 2304, 3, true, 15, 775, 769, false, 0x676d6aL, 0x140014L,
                                false, false, 0L, 0, false));
            }
        }
    }

    void drop(ShaderProgram p) {
        pipelines.entrySet().removeIf(e -> {
            if (p != null && e.getKey().shader() != p && e.getKey().shader() != p.ground) return false;
            e.getKey().shader().variants = null;
            long handle = e.getValue();
            gpu.slot.retired.add(() -> vkDestroyPipeline(gpu.dev, handle, null));
            return true;
        });
    }

    void close() {
        drop(null);
        if (fill != null) fill.release();
        if (probe != null) probe.release();
    }

    private boolean active(Target f) {
        return gpu.rendering && f.rgba == gpu.color && f.z == gpu.depth;
    }

    void begin(MemoryStack s, Target f, int clear) {
        if (active(f)) return;
        gpu.endPass();
        gpu.finishUploads();
        gpu.color = f.rgba;
        gpu.depth = f.z;
        VulkanTexture main = f.rgba != null ? f.rgba : f.z;
        var info = VkRenderingInfo.calloc(s).sType$Default().layerCount(1);
        info.renderArea().extent().set(main.w, main.h);
        if (f.rgba != null) {
            var color = VkRenderingAttachmentInfo.calloc(1, s);
            attach(f.rgba, color.get(0), curved(f) ? GammaCurve.LAYOUT : VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            f.rgba.cover = null;
            if ((clear & UNDEFINED) != 0) color.get(0).loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE);
            if ((clear & 16384) != 0)
                paint(
                        f,
                        color.get(0)
                                .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                                .clearValue()
                                .color());
            info.pColorAttachments(color);
        }
        if (f.z != null) {
            var depth = VkRenderingAttachmentInfo.calloc(s);
            attach(f.z, depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            if ((clear & 256) != 0)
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

    // ---- The background, drawn after what covers it.

    private static final int UNDEFINED = 1;
    private final Target canvas = new Target();
    private final float[] ground = new float[4];
    private boolean waiting, aside;
    private ShaderProgram fill, probe;

    void open() {
        var f = target(write);
        if (!gpu.bounds
                || PROFILE && FrameStats.without("background")
                || waiting
                || scissors
                || active(f)
                || !writeDepth
                || f.z == null
                || f.rgba == null
                || mask != 15
                || clearZ != 1) {
            clear(16640);
            return;
        }
        try (var s = MemoryStack.stackPush()) {
            begin(s, f, UNDEFINED | 256);
            var c = VkClearColorValue.calloc(s);
            paint(f, c);
            for (int i = 0; i < 4; i++) ground[i] = c.float32(i);
        }
        canvas.rgba = f.rgba;
        canvas.z = f.z;
        waiting = true;
    }

    void aside(boolean on) {
        if (!waiting || on == aside) return;
        aside = on;
        stream.aside(on);
        // Neither part may rely on what the other one left bound.
        resetBindings();
        gpu.lastPipeline = 0;
    }

    void behind() {
        if (!waiting) return;
        aside(false);
        waiting = false;
        try (var s = MemoryStack.stackPush()) {
            begin(s, canvas, 0);
            if (fill == null) {
                fill = new ShaderProgram();
                fill.name = "fill";
                fill.modules[0] = ShaderCache.module(s, FILL_VERTEX, Shaderc.shaderc_vertex_shader, "fill");
                fill.modules[1] = ShaderCache.module(s, FILL_PIXEL, Shaderc.shaderc_fragment_shader, "fill");
            }
            var key = new Key(
                    fill,
                    canvas.rgba.format,
                    canvas.z.format,
                    3,
                    0,
                    0,
                    -1,
                    false,
                    15,
                    -1,
                    -1,
                    false,
                    0,
                    0,
                    false,
                    false,
                    0,
                    0,
                    true);
            Long known = pipelines.get(key);
            long handle = known == null ? build(s, key, fill) : known;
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

    private static boolean curved(Target f) {
        return GammaCurve.active && f.rgba != null && f.rgba.surface;
    }

    private static void paint(Target f, VkClearColorValue out) {
        boolean map = graded(f);
        out.float32(0, map ? ColourGrade.map(0, red, green, blue) : red)
                .float32(1, map ? ColourGrade.map(1, red, green, blue) : green)
                .float32(2, map ? ColourGrade.map(2, red, green, blue) : blue)
                .float32(3, alpha);
        if (curved(f)) for (int i = 0; i < 3; i++) out.float32(i, GammaCurve.map(out.float32(i)));
    }

    void attach(VulkanTexture t, VkRenderingAttachmentInfo a, int layout) {
        if (t.layout == layout) gpu.barrier(t.id, t.aspect, 0, 1, layout, layout);
        else t.layout(layout);
        a.sType$Default()
                .imageView(t.target)
                .imageLayout(layout)
                .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
    }

    boolean bounds(VkRect2D rect, Target f) {
        var image = f.rgba != null ? f.rgba : f.z;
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
        if (!writeDepth || f.z == null) bits &= ~256;
        if (mask == 0 || f.rgba == null) bits &= ~16384;
        if ((bits & (16384 | 256)) == 0) return;
        try (var s = MemoryStack.stackPush()) {
            if (!scissors && !active(f)) {
                begin(s, f, bits);
                return;
            }
            var rect = VkRect2D.calloc(s);
            if (!bounds(rect, f)) return;
            var colour = VkClearColorValue.calloc(s);
            paint(f, colour);
            begin(s, f, 0);
            stream.clear(
                    ((bits & 16384) != 0 ? VK_IMAGE_ASPECT_COLOR_BIT : 0)
                            | ((bits & 256) != 0 ? VK_IMAGE_ASPECT_DEPTH_BIT : 0),
                    colour,
                    clearZ,
                    rect);
        }
    }

    static int format(Attribute a) {
        if (!a.enabled) return VK_FORMAT_R32G32B32A32_SFLOAT;
        int n = a.width;
        if (a.type == 5126) return VK_FORMAT_R32_SFLOAT + (n - 1) * 3;
        if (n == 3) n = 4;
        int base = switch (a.type) {
            case 5120 -> a.normalized ? VK_FORMAT_R8_SNORM : VK_FORMAT_R8_SSCALED;
            case 5121 -> a.normalized ? VK_FORMAT_R8_UNORM : VK_FORMAT_R8_USCALED;
            case 5122 -> a.normalized ? VK_FORMAT_R16_SNORM : VK_FORMAT_R16_SSCALED;
            case 5123 -> a.normalized ? VK_FORMAT_R16_UNORM : VK_FORMAT_R16_USCALED;
            default -> throw new IllegalStateException("vertex component type " + a.type);
        };
        return base + (n == 1 ? 0 : n == 2 ? 7 : a.type <= 5121 ? 28 : 21);
    }

    /** Added to a logic operation that takes the place of the blend factors. */
    private static final int LOGIC = 1 << 24;

    private static int alpha(int factors) {
        return factors >> 10 == 0 ? factors : (factors >> 10) - 1;
    }

    private static int factor(int a) {
        return switch (a) {
            case 0, 1 -> a;
            case 768, 769, 770, 771, 772, 773, 774, 775, 776 ->
                switch (a) {
                    case 768 -> 2;
                    case 769 -> 3;
                    case 770 -> 6;
                    case 771 -> 7;
                    case 772 -> 8;
                    case 773 -> 9;
                    case 774 -> 4;
                    case 775 -> 5;
                    default -> 14;
                };
            default -> throw new IllegalStateException("blend factor " + a);
        };
    }

    /** Bit of Key.grade above the mode of Grade and that of Curve. */
    private static final int SKIP = 16, WHOLE = 32, FAST = 64, EARLY = 128, TILED = 256, MIPS = 512, FULL_LIGHT = 1024;

    private static int fogBits() {
        int m = TerrainShaders.fogMode;
        return ((m >= 0 && m <= 2 ? m : 3) << 11) | (TerrainShaders.fullLight ? FULL_LIGHT : 0);
    }

    private long build(MemoryStack s, Key key, ShaderProgram p) {
        int curve = key.grade >> 2 & 3;
        boolean reads = curve == GammaCurve.READ;
        var stages = VkPipelineShaderStageCreateInfo.calloc(p.modules[2] == 0 ? 2 : 3, s);
        for (int i = 0; i < stages.capacity(); i++)
            stages.get(i)
                    .sType$Default()
                    .module(
                            i == 0 && key.pulled
                                    ? p.pulled
                                    : i == 1 && reads
                                            ? p.reading(s)
                                            : i == 1 && key.neutral ? p.neutral.module : p.modules[i])
                    .pName(s.UTF8("main"))
                    .stage(
                            i == 0
                                    ? VK_SHADER_STAGE_VERTEX_BIT
                                    : i == 1 ? VK_SHADER_STAGE_FRAGMENT_BIT : VK_SHADER_STAGE_GEOMETRY_BIT);
        if (key.grade != 0) {
            // See Program.GRADE, Curve.CODE and Ground.PIXELS.
            var entries = VkSpecializationMapEntry.calloc(7, s);
            for (int i = 0; i < 7; i++) entries.get(i).set(i, i * 4, 4);
            stages.get(1)
                    .pSpecializationInfo(VkSpecializationInfo.calloc(s)
                            .pMapEntries(entries)
                            .pData(s.malloc(28)
                                    .putInt(0, key.grade & 3)
                                    .putInt(4, curve)
                                    .putInt(8, key.src)
                                    .putInt(12, key.dst)
                                    .putInt(16, key.grade & SKIP)
                                    .putInt(20, key.grade & WHOLE)
                                    .putInt(24, (key.grade >> 6) & 127)));
        }
        int n = key.pulled ? 0 : Integer.bitCount(p.attributes);
        var attribs = VkVertexInputAttributeDescription.calloc(n, s);
        var bindings = VkVertexInputBindingDescription.calloc(n, s);
        int streams = 0, binding = 0;
        for (int i = 0, j = 0; j < n && i < 8; i++)
            if ((p.attributes & (1 << i)) != 0) {
                int delta = (int) (key.fields >>> (i * 8)) & 255;
                if (delta == 0) {
                    int st = (int) (key.strides >>> (i * 8)) & 255;
                    binding = i;
                    bindings.get(streams++)
                            .binding(i)
                            .stride(st & 127)
                            .inputRate((st & 128) != 0 ? VK_VERTEX_INPUT_RATE_INSTANCE : VK_VERTEX_INPUT_RATE_VERTEX);
                }
                int fmt = (int) (key.formats >>> (i * 8)) & 255;
                attribs.get(j++)
                        .location(i)
                        .binding(binding)
                        .offset(delta)
                        .format(p.terrain && i == 1 ? VK_FORMAT_R32G32B32A32_UINT : fmt);
            }
        bindings.limit(streams);
        var vi = VkPipelineVertexInputStateCreateInfo.calloc(s)
                .sType$Default()
                .pVertexBindingDescriptions(bindings)
                .pVertexAttributeDescriptions(attribs);
        var clip = VkPipelineViewportDepthClipControlCreateInfoEXT.calloc(s)
                .sType$Default()
                .negativeOneToOne(true);
        var vp = VkPipelineViewportStateCreateInfo.calloc(s)
                .sType$Default()
                .pNext(clip)
                .viewportCount(1)
                .scissorCount(1);
        var raster = VkPipelineRasterizationStateCreateInfo.calloc(s)
                .sType$Default()
                .lineWidth(1)
                .frontFace(key.front == 2305 ? VK_FRONT_FACE_CLOCKWISE : VK_FRONT_FACE_COUNTER_CLOCKWISE)
                .cullMode(
                        key.face == 0
                                ? VK_CULL_MODE_NONE
                                : key.face == 1029 ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_FRONT_BIT)
                .depthBiasEnable(key.offset);
        var depth = VkPipelineDepthStencilStateCreateInfo.calloc(s)
                .sType$Default()
                .depthTestEnable(key.compare >= 0)
                .depthWriteEnable(key.writeZ)
                .depthCompareOp(Math.max(0, key.compare));
        // Only pixels that still have the cleared depth.
        if (key.behind) depth.depthBoundsTestEnable(true).minDepthBounds(1).maxDepthBounds(1);
        var formats = VkPipelineRenderingCreateInfo.calloc(s).sType$Default().depthAttachmentFormat(key.depth);
        var blending = VkPipelineColorBlendStateCreateInfo.calloc(s).sType$Default();
        if (key.color != 0) {
            formats.pColorAttachmentFormats(s.ints(key.color));
            var colors = VkPipelineColorBlendAttachmentState.calloc(1, s);
            boolean logic = key.src >= LOGIC;
            var c = colors.get(0).colorWriteMask(key.mask).blendEnable(key.src >= 0 && !logic && !reads);
            if (logic) blending.logicOpEnable(true).logicOp(key.src - LOGIC);
            else if (key.src >= 0)
                c.srcColorBlendFactor(factor(key.src & 1023))
                        .dstColorBlendFactor(factor(key.dst & 1023))
                        .srcAlphaBlendFactor(factor(alpha(key.src)))
                        .dstAlphaBlendFactor(factor(alpha(key.dst)));
            blending.pAttachments(colors);
        }
        var info = VkGraphicsPipelineCreateInfo.calloc(1, s);
        info.get(0)
                .sType$Default()
                .pNext(formats)
                .layout(layout)
                .pStages(stages)
                .pVertexInputState(vi)
                .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(s)
                        .sType$Default()
                        .topology(key.mode))
                .pViewportState(vp)
                .pRasterizationState(raster)
                .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(s)
                        .sType$Default()
                        .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                .pDepthStencilState(depth)
                .pColorBlendState(blending)
                .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(s)
                        .sType$Default()
                        .pDynamicStates(s.ints(
                                VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR, VK_DYNAMIC_STATE_DEPTH_BIAS)));
        var handle = s.mallocLong(1);
        check(vkCreateGraphicsPipelines(gpu.dev, gpu.pipelineCache, info, null, handle));
        pipelines.put(key, handle.get(0));
        created++;
        return handle.get(0);
    }

    /** @param storage terrain buffer that the shader reads, or 0 */
    private void descriptors(ShaderProgram p, Target f, long storage) {
        int changed = 0;
        for (int i = 0; i < 4; i++) {
            if (i != 0 && !p.blocks[i - 1]) continue;
            int size = p.bytes, off;
            if (i == 0) {
                off = p.parameters();
            } else {
                int slot = p.bindings[i - 1];
                Data b = blocks[slot];
                if (b == null || b.shadow == null)
                    throw new IllegalStateException("unbound " + ShaderProgram.BLOCKS[i - 1]);
                size = blockSizes[slot];
                off = b.expose(blockAt[slot], size, 0);
            }
            // Allocations are immutable and uniquely identified by offset
            // until the slot is submitted. A changed size gets a new offset.
            if (uniformOffsets[i] == off && ranges[i] == size) continue;
            ranges[i] = size;
            uniformOffsets[i] = off;
            changed |= 1 << i;
        }
        for (int i = 0; i < p.samplers; i++) {
            VulkanTexture image = images.get(textures[p.units[i]]);
            if (image == null || image.id == 0 || image == f.rgba || image == f.z) image = white;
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
    private int inputs(Mesh m, ShaderProgram p) {
        if (!m.valid || m.attributes != p.attributes || m.terrain != p.terrain) return describe(m, p);
        int required = 0;
        for (int mask = m.sources; mask != 0; mask &= mask - 1) {
            int i = Integer.numberOfTrailingZeros(mask);
            Attribute a = m.input[i];
            if (!a.enabled) continue;
            Data b = a.buffer;
            if (b.staticStride < 0 || stride(a) != ((m.strides >>> (i * 8)) & 127)) return describe(m, p);
            if (b.shadow != null) required += ((b.size + a.stride - 1) / a.stride) * stride(a) + 16;
        }
        layoutHits++;
        return required;
    }

    private int describe(Mesh m, ShaderProgram p) {
        long formats = 0, strides = 0, fields = 0;
        Attribute base = null;
        int required = 0, sources = p.attributes & 255;
        m.valid = false;
        for (int i = 0; i < 8; i++)
            if ((p.attributes & (1 << i)) != 0) {
                Attribute a = m.input[i];
                formats |= (long) format(a) << (i * 8);
                if (!a.enabled) {
                    base = null;
                    continue;
                }
                if (a.buffer.staticStride < 0) freeze(a.buffer, a.stride);
                need(a.stride < 128 && a.divisor <= 1, "vertex layout");
                int step = stride(a);
                strides |= (long) (step | a.divisor << 7) << (i * 8);
                int delta = base == null ? 0 : a.offset - base.offset;
                if (FIELDS
                        && !p.terrain
                        && delta > 0
                        && delta < step
                        && a.buffer == base.buffer
                        && a.stride == base.stride
                        && a.divisor == base.divisor) {
                    fields |= (long) delta << (i * 8);
                    sources &= ~(1 << i);
                } else {
                    base = a;
                    if (a.buffer.shadow != null) required += ((a.buffer.size + a.stride - 1) / a.stride) * step + 16;
                }
            }
        m.formats = formats;
        m.strides = strides;
        m.fields = fields;
        m.sources = sources;
        m.attributes = p.attributes;
        m.terrain = p.terrain;
        m.valid = true;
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
            var a = mesh.input[i];
            long id = gpu.slot.arena.id;
            int at = 0;
            if (a.enabled) {
                Data b = a.buffer;
                if (b.shadow != null) {
                    if (b != last) {
                        mapped = b.expose(0, b.size, a.stride);
                        last = b;
                    }
                    at = mapped;
                } else id = b.storage.id;
                at += a.offset;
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
            MemoryStack s,
            ShaderProgram p,
            Target f,
            int mode,
            Mesh mesh,
            long storage,
            int start,
            int count,
            int instances) {
        prepare(s, p, f, mode, mesh, storage, start, count, instances, 0);
    }

    /** Pipeline for the current state, with every other binding made. Nothing may flush uploads after this. */
    private void prepare(
            MemoryStack s,
            ShaderProgram p,
            Target f,
            int mode,
            Mesh mesh,
            long storage,
            int start,
            int count,
            int instances,
            int extraGrade) {
        int surfaceHeight = f.rgba != null && f.rgba.surface ? f.rgba.h : 0;
        boolean depth = test && f.z != null, pulled = storage != 0;
        long formats = pulled ? 0 : mesh.formats,
                strides = pulled ? 0 : mesh.strides,
                fields = pulled ? 0 : mesh.fields;
        int color = f.rgba == null ? 0 : f.rgba.format, depthFormat = f.z == null ? 0 : f.z.format;
        int topology = mode >= 3 ? mode - 1 : mode,
                culling = cull ? face : 0,
                winding = surfaceHeight == 0 ? front : front ^ 1;
        int depthTest = depth ? compare - 512 : -1, from = blend ? src : -1, to = blend ? dst : -1;
        if (logic && gpu.logic) {
            from = LOGIC + operation;
            to = -1;
        }
        boolean writeZ = depth && writeDepth;
        boolean neutral = p.neutral != null && p.neutral.enabled(p.data);
        int grade = graded(f) ? ColourGrade.mode(blend, src, dst) : ColourGrade.NONE, curve = GammaCurve.NONE;
        if (curved(f) && (mask & 7) != 0) {
            if (p.pixels == null || logic && gpu.logic || (src | dst) >> 10 != 0)
                GammaCurve.overlap(p.name + " " + src + " " + dst);
            else if (!blend || GammaCurve.sharp(p, mesh, start, count, instances)) curve = GammaCurve.PLAIN;
            else {
                curve = GammaCurve.READ;
                GammaCurve.read(p, instances > 1 || count > 6);
                // Without any effect on colour or depth.
                if (!writeZ && src == 770 && (dst == 771 || dst == 1)) grade |= SKIP;
            }
            grade |= curve << 2;
        }
        grade |= extraGrade;
        Variant hit = p.variants, prior = null;
        while (hit != null) {
            var key = hit.key;
            if (key.color == color
                    && key.depth == depthFormat
                    && key.mode == topology
                    && key.face == culling
                    && key.front == winding
                    && key.compare == depthTest
                    && key.writeZ == writeZ
                    && key.mask == mask
                    && key.src == from
                    && key.dst == to
                    && key.offset == offset
                    && key.formats == formats
                    && key.strides == strides
                    && key.pulled == pulled
                    && key.neutral == neutral
                    && key.fields == fields
                    && key.grade == grade
                    && key.behind == aside) break;
            prior = hit;
            hit = hit.next;
        }
        if (hit == null) {
            var key = new Key(
                    p,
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
                    neutral,
                    fields,
                    grade,
                    aside);
            Long existing = pipelines.get(key);
            p.variants = hit = new Variant(key, existing != null ? existing : build(s, key), p.variants);
        } else if (prior != null) {
            variantHits++;
            prior.next = hit.next;
            hit.next = p.variants;
            p.variants = hit;
        }
        descriptors(p, f, storage);
        begin(s, f, 0);
        if (hit.handle != gpu.lastPipeline) {
            stream.pipeline(hit.handle);
            gpu.lastPipeline = hit.handle;
        }
        dynamicState(clipRect, surfaceHeight);
        if ((grade & 3) != ColourGrade.NONE && corrected != ColourGrade.version) {
            corrected = ColourGrade.version;
            stream.grade(ColourGrade.rows);
        }
        if (curve == GammaCurve.NONE) return;
        if (curved != GammaCurve.version) {
            curved = GammaCurve.version;
            stream.curve(GammaCurve.power);
        }
        if (curve == GammaCurve.READ) {
            stream.under(under == f.rgba.target ? 0 : f.rgba.target);
            under = f.rgba.target;
        }
    }

    private int corrected = -1, curved = -1;
    private long under;

    private void room(ShaderProgram p, int required) {
        required += p.bytes + 4 * gpu.alignment + 256;
        for (int i = 0; i < p.blocks.length; i++) if (p.blocks[i]) required += blockSizes[p.bindings[i]];
        need(required <= gpu.slot.arena.mapped.capacity() - VulkanDevice.START, "draw exceeds upload ring");
        if (required + gpu.slot.used > gpu.slot.arena.mapped.capacity()) gpu.flushUploads();
        if (gpu.sent != serial) resetBindings();
    }

    private void issued(ShaderProgram p, int n) {
        if (VulkanDevice.PROFILE) {
            categories.merge(p.name, 1L, Long::sum);
            FrameStats.issued(p.name, n);
        }
        draws++;
        if (p.pulled != 0 && terrain++ == 0) {
            first = swap.presents;
            System.out.println("VULKAN_TERRAIN first=" + first + " commands=" + n + " shader=" + p.name);
        }
    }

    void draw(int mode, int start, int count, int instances) {
        var p = programs.get(program);
        need(p != null, "draw without shader");
        Target f = target(write);
        if (viewport[2] <= 0 || viewport[3] <= 0) return;
        try (var s = MemoryStack.stackPush()) {
            if (!bounds(clipRect.get(0), f)) return;
            Mesh mesh = meshes.get(array);
            int step = GammaCurve.active && blend && mode == 4 && instances == 1 && curved(f)
                    ? GammaCurve.step(p, mesh, start, count)
                    : count;
            for (int end = start + count; start < end; start += step) {
                room(p, inputs(mesh, p));
                prepare(s, p, f, mode, mesh, 0, start, step, instances);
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
        if (p == null || p.ground == null || PROFILE && FrameStats.without("ground")) return null;
        var f = target(write);
        return TerrainShaders.fill(p, p.ground, f.rgba != null && f.rgba.surface ? f.rgba.h : 0, camera)
                ? p.ground
                : null;
    }

    /** A pass that {@link TerrainRenderer#record} fills in later. */
    boolean ground(int kind, Vector3d camera) {
        var p = quick(camera);
        if (p == null) return false;
        Target f = target(write);
        try (var s = MemoryStack.stackPush()) {
            if (viewport[2] <= 0 || viewport[3] <= 0 || !bounds(clipRect.get(0), f)) return false;
            room(p, 16);
            // The second pass can come after an early submission, when nothing is left to record.
            if (kind == 0 || OpenGlOnVulkan.ground.which != gpu.frame()) OpenGlOnVulkan.ground.claim();
            if (kind == 0) {
                var light = GammaCurve.image(programs.get(program), "lighttex");
                boolean isWhole = OpenGlOnVulkan.ground.whole(light) && !(PROFILE && FrameStats.without("whole"));
                int tiledBits =
                        OpenGlOnVulkan.ground.greedy() ? TILED | (OpenGlOnVulkan.ground.atlasMips() ? MIPS : 0) : 0;
                int extra = (OpenGlOnVulkan.ground.flagsValid() ? FAST : 0) | (isWhole ? EARLY : 0) | fogBits();
                prepare(s, p, f, 4, null, OpenGlOnVulkan.ground.buffer(), 0, QUADS, 1, extra);
                if (!indexedBound) {
                    stream.index(indices.id);
                    indexedBound = true;
                }
                if (probe == null && gpu.probes) probe = OcclusionProbe.link(s);
                long handle = 0;
                if (gpu.probes && f.rgba != null && f.z != null && test && writeDepth && compare == 515) {
                    var key = new Key(
                            probe,
                            f.rgba.format,
                            f.z.format,
                            3,
                            0,
                            0,
                            3,
                            false,
                            0,
                            -1,
                            -1,
                            false,
                            0,
                            0,
                            false,
                            false,
                            0,
                            0,
                            false);
                    Long known = pipelines.get(key);
                    handle = known == null ? build(s, key, probe) : known;
                }
                long cut = gpu.lastPipeline, whole = cut, hiddenPipe = cut;
                var k = p.variants.key;
                if (tiledBits != 0) {
                    var hk = new Key(
                            p,
                            k.color,
                            k.depth,
                            k.mode,
                            k.face,
                            k.front,
                            k.compare,
                            k.writeZ,
                            k.mask,
                            k.src,
                            k.dst,
                            k.offset,
                            k.formats,
                            k.strides,
                            k.pulled,
                            k.neutral,
                            k.fields,
                            k.grade | tiledBits,
                            k.behind);
                    Long hKnown = pipelines.get(hk);
                    hiddenPipe = hKnown == null ? build(s, hk, p) : hKnown;
                } else hiddenPipe = cut;
                if (isWhole) {
                    var key = new Key(
                            p,
                            k.color,
                            k.depth,
                            k.mode,
                            k.face,
                            k.front,
                            k.compare,
                            k.writeZ,
                            k.mask,
                            k.src,
                            k.dst,
                            k.offset,
                            k.formats,
                            k.strides,
                            k.pulled,
                            k.neutral,
                            k.fields,
                            k.grade | WHOLE | tiledBits,
                            k.behind);
                    Long known = pipelines.get(key);
                    whole = known == null ? build(s, key, p) : known;
                } else whole = hiddenPipe;
                OpenGlOnVulkan.ground.target(f, cut, whole, hiddenPipe, handle);
            } else {
                int wExtra = (OpenGlOnVulkan.ground.flagsValid() ? FAST : 0)
                        | (OpenGlOnVulkan.ground.greedy() ? TILED | (OpenGlOnVulkan.ground.atlasMips() ? MIPS : 0) : 0)
                        | fogBits();
                prepare(s, p, f, 4, null, OpenGlOnVulkan.ground.buffer(), 0, QUADS, 1, wExtra);
                if (!indexedBound) {
                    stream.index(indices.id);
                    indexedBound = true;
                }
            }
            issued(p, 0);
            stream.ground(kind);
            return true;
        }
    }

    /** The given commands at once with the quick program, if it applies. */
    boolean packets(int[] list, int n, Vector3d camera) {
        var p = quick(camera);
        if (p == null) return false;
        Target f = target(write);
        if (n == 0 || viewport[2] <= 0 || viewport[3] <= 0) return true;
        try (var s = MemoryStack.stackPush()) {
            if (!bounds(clipRect.get(0), f)) return true;
            room(p, n * 20 + 16);
            prepare(s, p, f, 4, null, OpenGlOnVulkan.ground.buffer(), 0, QUADS, 1);
            if (OpenGlOnVulkan.ground.greedy()) {
                var k = p.variants.key;
                var tk = new Key(
                        p,
                        k.color,
                        k.depth,
                        k.mode,
                        k.face,
                        k.front,
                        k.compare,
                        k.writeZ,
                        k.mask,
                        k.src,
                        k.dst,
                        k.offset,
                        k.formats,
                        k.strides,
                        k.pulled,
                        k.neutral,
                        k.fields,
                        k.grade | TILED | (OpenGlOnVulkan.ground.atlasMips() ? MIPS : 0) | fogBits(),
                        k.behind);
                Long known = pipelines.get(tk);
                long tp = known == null ? build(s, tk, p) : known;
                if (tp != gpu.lastPipeline) {
                    stream.pipeline(tp);
                    gpu.lastPipeline = tp;
                }
            }
            if (!indexedBound) {
                stream.index(indices.id);
                indexedBound = true;
            }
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
            issued(p, n);
        }
        return true;
    }

    /**
     * Indexed quads with any program that has a stage for them.
     * @param at where an earlier call in this submission left the same list, or -1
     * @return where the list is now
     */
    int packets(ShaderProgram p, long buffer, int[] list, int n, int at) {
        Target f = target(write);
        if (n == 0 || viewport[2] <= 0 || viewport[3] <= 0) return at;
        try (var s = MemoryStack.stackPush()) {
            if (!bounds(clipRect.get(0), f)) return at;
            long sent = gpu.sent;
            room(p, n * 20 + 16);
            if (sent != gpu.sent) at = -1;
            prepare(s, p, f, 4, null, buffer, 0, QUADS, 1);
            if (!indexedBound) {
                stream.index(indices.id);
                indexedBound = true;
            }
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
            issued(p, n);
            return at;
        }
    }
}
