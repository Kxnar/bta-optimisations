package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.check;
import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.vulkan.VK13.*;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportDepthClipControlCreateInfoEXT;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkSpecializationInfo;
import org.lwjgl.vulkan.VkSpecializationMapEntry;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;

/** Turns a {@link PipelineKey} into a Vulkan pipeline. This is slow, so {@link PipelineLibrary} keeps the result. */
final class PipelineBuilder {
    private PipelineBuilder() {}

    private static final int[] STAGE_BITS = {
        VK_SHADER_STAGE_VERTEX_BIT, VK_SHADER_STAGE_FRAGMENT_BIT, VK_SHADER_STAGE_GEOMETRY_BIT
    };
    /** Vertex attributes that a BTA shader can have. */
    private static final int LOCATIONS = 8;
    /** The location where BTA's terrain vertices keep their packed integers. */
    private static final int TERRAIN_INTEGERS = 1;

    /** @return a handle that the caller has to destroy */
    static long build(MemoryStack stack, PipelineKey key, long layout) {
        var state = key.state();
        var info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
        info.get(0)
                .sType$Default()
                .pNext(imageFormats(stack, state))
                .layout(layout)
                .pStages(shaders(stack, key))
                .pVertexInputState(vertexInput(stack, key))
                .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                        .sType$Default()
                        .topology(state.topology()))
                .pViewportState(viewport(stack))
                .pRasterizationState(rasterization(stack, state))
                .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack)
                        .sType$Default()
                        .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                .pDepthStencilState(depth(stack, state))
                .pColorBlendState(blending(stack, state))
                .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack)
                        .sType$Default()
                        .pDynamicStates(stack.ints(
                                VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR, VK_DYNAMIC_STATE_DEPTH_BIAS)));
        var handle = stack.mallocLong(1);
        check(vkCreateGraphicsPipelines(gpu.device, gpu.pipelineCache, info, null, handle));
        return handle.get(0);
    }

    private static VkPipelineRenderingCreateInfo imageFormats(MemoryStack stack, PipelineState state) {
        var formats =
                VkPipelineRenderingCreateInfo.calloc(stack).sType$Default().depthAttachmentFormat(state.depthFormat());
        if (state.colorFormat() != 0) formats.pColorAttachmentFormats(stack.ints(state.colorFormat()));
        return formats;
    }

    private static VkPipelineShaderStageCreateInfo.Buffer shaders(MemoryStack stack, PipelineKey key) {
        var program = key.shader();
        var state = key.state();
        var stages =
                VkPipelineShaderStageCreateInfo.calloc(program.modules[ShaderProgram.GEOMETRY] == 0 ? 2 : 3, stack);
        for (int i = 0; i < stages.capacity(); i++) {
            stages.get(i)
                    .sType$Default()
                    .module(module(stack, program, state, i))
                    .pName(stack.UTF8("main"))
                    .stage(STAGE_BITS[i]);
        }
        if (state.features() != 0) stages.get(ShaderProgram.FRAGMENT).pSpecializationInfo(features(stack, state));
        return stages;
    }

    private static long module(MemoryStack stack, ShaderProgram program, PipelineState state, int stage) {
        if (stage == ShaderProgram.VERTEX && state.pullsVertices()) return program.packetModule;
        if (stage == ShaderProgram.FRAGMENT && readsImage(state)) return program.readingModule(stack);
        return program.modules[stage];
    }

    /** Whether the shader blends by itself, with the pixel that it reads from the image. */
    private static boolean readsImage(PipelineState state) {
        return ShaderFeatures.gammaMode(state.features()) == GammaCurve.READ;
    }

    /** The constants by their constant_id in passes.glsl, terrain.frag and post_*.frag. */
    private static VkSpecializationInfo features(MemoryStack stack, PipelineState state) {
        int features = state.features();
        int[] constants = {
            ShaderFeatures.gradeMode(features),
            ShaderFeatures.gammaMode(features),
            state.blendSource(),
            state.blendDestination(),
            switchFor(features, ShaderFeatures.SKIP_INVISIBLE),
            switchFor(features, ShaderFeatures.NO_HOLES),
            switchFor(features, ShaderFeatures.QUAD_FLAGS),
            switchFor(features, ShaderFeatures.ALPHA_FROM_TEXTURE),
            ShaderFeatures.fogMode(features),
            switchFor(features, ShaderFeatures.NO_MIPMAPS),
            switchFor(features, ShaderFeatures.FULL_LIGHTMAP),
            switchFor(features, ShaderFeatures.ONLY_DEPTH),
            switchFor(features, ShaderFeatures.SQRT_GAMMA),
            switchFor(features, ShaderFeatures.RED_EFFECT)
        };
        var entries = VkSpecializationMapEntry.calloc(constants.length, stack);
        var data = stack.malloc(constants.length * Integer.BYTES);
        for (int id = 0; id < constants.length; id++) {
            int offset = id * Integer.BYTES;
            entries.get(id).set(id, offset, Integer.BYTES);
            data.putInt(offset, constants[id]);
        }
        return VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(data);
    }

    private static int switchFor(int features, int feature) {
        return (features & feature) != 0 ? VK_TRUE : VK_FALSE;
    }

    private static VkPipelineVertexInputStateCreateInfo vertexInput(MemoryStack stack, PipelineKey key) {
        var program = key.shader();
        var state = key.state();
        int usedLocations = state.pullsVertices() ? 0 : program.vertexLocations;
        int count = Integer.bitCount(usedLocations);
        var attributes = VkVertexInputAttributeDescription.calloc(count, stack);
        var buffers = VkVertexInputBindingDescription.calloc(count, stack);
        // Each attribute has a buffer binding of its own, often pointing at the same first vertex.
        for (int location = 0; location < LOCATIONS; location++) {
            if ((usedLocations & 1 << location) == 0) continue;
            int stride = PipelineState.byteOf(state.vertexStrides(), location);
            boolean isPerInstance = (stride & PipelineState.PER_INSTANCE) != 0;
            buffers.get()
                    .binding(location)
                    .stride(stride & ~PipelineState.PER_INSTANCE)
                    .inputRate(isPerInstance ? VK_VERTEX_INPUT_RATE_INSTANCE : VK_VERTEX_INPUT_RATE_VERTEX);
            boolean isPacked = program.readsTerrainVertices && location == TERRAIN_INTEGERS;
            attributes
                    .get()
                    .location(location)
                    .binding(location)
                    .offset(PipelineState.byteOf(state.vertexOffsets(), location))
                    .format(
                            isPacked
                                    ? VK_FORMAT_R32G32B32A32_UINT
                                    : PipelineState.byteOf(state.vertexFormats(), location));
        }
        buffers.flip();
        attributes.flip();
        return VkPipelineVertexInputStateCreateInfo.calloc(stack)
                .sType$Default()
                .pVertexBindingDescriptions(buffers)
                .pVertexAttributeDescriptions(attributes);
    }

    private static VkPipelineViewportStateCreateInfo viewport(MemoryStack stack) {
        // OpenGL's depth goes from -1 to 1, and Vulkan's from 0 to 1.
        var openGlDepth = VkPipelineViewportDepthClipControlCreateInfoEXT.calloc(stack)
                .sType$Default()
                .negativeOneToOne(true);
        return VkPipelineViewportStateCreateInfo.calloc(stack)
                .sType$Default()
                .pNext(openGlDepth)
                .viewportCount(1)
                .scissorCount(1);
    }

    private static VkPipelineRasterizationStateCreateInfo rasterization(MemoryStack stack, PipelineState state) {
        int cull = switch (state.cullFace()) {
            case 0 -> VK_CULL_MODE_NONE;
            case GL_BACK -> VK_CULL_MODE_BACK_BIT;
            default -> VK_CULL_MODE_FRONT_BIT;
        };
        return VkPipelineRasterizationStateCreateInfo.calloc(stack)
                .sType$Default()
                .lineWidth(1)
                // Rows go the other way in Vulkan, which turns every outline around.
                .frontFace(state.frontFace() == GL_CCW ? VK_FRONT_FACE_CLOCKWISE : VK_FRONT_FACE_COUNTER_CLOCKWISE)
                .cullMode(cull)
                .depthBiasEnable(state.depthBias());
    }

    private static VkPipelineDepthStencilStateCreateInfo depth(MemoryStack stack, PipelineState state) {
        var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                .sType$Default()
                .depthTestEnable(state.depthCompare() != PipelineState.NO_DEPTH_TEST)
                .depthWriteEnable(state.depthWrite())
                .depthCompareOp(Math.max(0, state.depthCompare()));
        // Only pixels that still have the cleared depth.
        if (state.onlyBackground())
            depth.depthBoundsTestEnable(true).minDepthBounds(1).maxDepthBounds(1);
        return depth;
    }

    private static VkPipelineColorBlendStateCreateInfo blending(MemoryStack stack, PipelineState state) {
        var blending = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
        if (state.colorFormat() == 0) return blending;
        int source = state.blendSource(), destination = state.blendDestination();
        var image = VkPipelineColorBlendAttachmentState.calloc(1, stack);
        image.get(0).colorWriteMask(state.colorMask());
        if (source >= PipelineState.LOGIC_OPERATION) {
            blending.logicOpEnable(true).logicOp(source - PipelineState.LOGIC_OPERATION);
        } else if (source >= 0) {
            image.get(0)
                    .blendEnable(!readsImage(state))
                    .srcColorBlendFactor(blendFactor(PipelineState.colorFactor(source)))
                    .dstColorBlendFactor(blendFactor(PipelineState.colorFactor(destination)))
                    .srcAlphaBlendFactor(blendFactor(PipelineState.alphaFactor(source)))
                    .dstAlphaBlendFactor(blendFactor(PipelineState.alphaFactor(destination)));
        }
        return blending.pAttachments(image);
    }

    private static int blendFactor(int openGl) {
        return switch (openGl) {
            case GL_ZERO -> VK_BLEND_FACTOR_ZERO;
            case GL_ONE -> VK_BLEND_FACTOR_ONE;
            case GL_SRC_COLOR -> VK_BLEND_FACTOR_SRC_COLOR;
            case GL_ONE_MINUS_SRC_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
            case GL_SRC_ALPHA -> VK_BLEND_FACTOR_SRC_ALPHA;
            case GL_ONE_MINUS_SRC_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            case GL_DST_ALPHA -> VK_BLEND_FACTOR_DST_ALPHA;
            case GL_ONE_MINUS_DST_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
            case GL_DST_COLOR -> VK_BLEND_FACTOR_DST_COLOR;
            case GL_ONE_MINUS_DST_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
            case GL_SRC_ALPHA_SATURATE -> VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
            default -> throw new IllegalStateException("blend factor " + openGl);
        };
    }

    /** The VkFormat of an OpenGL vertex attribute. */
    static int vertexFormat(VertexAttribute attribute) {
        if (!attribute.enabled) return VK_FORMAT_R32G32B32A32_SFLOAT;
        int width = attribute.width;
        boolean normalized = attribute.normalized;
        // Few GPUs can read three small components, so this reads the byte or short behind them as a fourth.
        int paddedWidth = width == 3 ? 4 : width;
        return switch (attribute.type) {
            case GL_FLOAT ->
                forWidth(
                        width,
                        VK_FORMAT_R32_SFLOAT,
                        VK_FORMAT_R32G32_SFLOAT,
                        VK_FORMAT_R32G32B32_SFLOAT,
                        VK_FORMAT_R32G32B32A32_SFLOAT);
            case GL_BYTE ->
                normalized
                        ? forWidth(paddedWidth, VK_FORMAT_R8_SNORM, VK_FORMAT_R8G8_SNORM, 0, VK_FORMAT_R8G8B8A8_SNORM)
                        : forWidth(
                                paddedWidth,
                                VK_FORMAT_R8_SSCALED,
                                VK_FORMAT_R8G8_SSCALED,
                                0,
                                VK_FORMAT_R8G8B8A8_SSCALED);
            case GL_UNSIGNED_BYTE ->
                normalized
                        ? forWidth(paddedWidth, VK_FORMAT_R8_UNORM, VK_FORMAT_R8G8_UNORM, 0, VK_FORMAT_R8G8B8A8_UNORM)
                        : forWidth(
                                paddedWidth,
                                VK_FORMAT_R8_USCALED,
                                VK_FORMAT_R8G8_USCALED,
                                0,
                                VK_FORMAT_R8G8B8A8_USCALED);
            case GL_SHORT ->
                normalized
                        ? forWidth(
                                paddedWidth,
                                VK_FORMAT_R16_SNORM,
                                VK_FORMAT_R16G16_SNORM,
                                0,
                                VK_FORMAT_R16G16B16A16_SNORM)
                        : forWidth(
                                paddedWidth,
                                VK_FORMAT_R16_SSCALED,
                                VK_FORMAT_R16G16_SSCALED,
                                0,
                                VK_FORMAT_R16G16B16A16_SSCALED);
            case GL_UNSIGNED_SHORT ->
                normalized
                        ? forWidth(
                                paddedWidth,
                                VK_FORMAT_R16_UNORM,
                                VK_FORMAT_R16G16_UNORM,
                                0,
                                VK_FORMAT_R16G16B16A16_UNORM)
                        : forWidth(
                                paddedWidth,
                                VK_FORMAT_R16_USCALED,
                                VK_FORMAT_R16G16_USCALED,
                                0,
                                VK_FORMAT_R16G16B16A16_USCALED);
            default -> throw new IllegalStateException("vertex component type " + attribute.type);
        };
    }

    /** Picks the format for 1, 2, 3 or 4 components. */
    private static int forWidth(int width, int one, int two, int three, int four) {
        return switch (width) {
            case 1 -> one;
            case 2 -> two;
            case 3 -> three;
            default -> four;
        };
    }
}
