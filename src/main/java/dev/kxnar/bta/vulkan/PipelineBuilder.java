package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.check;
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

/** Turns a {@link PipelineKey} into a Vulkan pipeline. This is slow, so {@link DrawPipelines} keeps the result. */
final class PipelineBuilder {
    private PipelineBuilder() {}

    private static final int VERTEX = 0, FRAGMENT = 1, GEOMETRY = 2;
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
        check(vkCreateGraphicsPipelines(VulkanDevice.gpu.dev, VulkanDevice.gpu.pipelineCache, info, null, handle));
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
        var stages = VkPipelineShaderStageCreateInfo.calloc(program.modules[GEOMETRY] == 0 ? 2 : 3, stack);
        for (int i = 0; i < stages.capacity(); i++) {
            stages.get(i)
                    .sType$Default()
                    .module(module(stack, program, state, i))
                    .pName(stack.UTF8("main"))
                    .stage(STAGE_BITS[i]);
        }
        if (state.features() != 0) stages.get(FRAGMENT).pSpecializationInfo(features(stack, state));
        return stages;
    }

    private static long module(MemoryStack stack, ShaderProgram program, PipelineState state, int stage) {
        if (stage == VERTEX && state.pullsVertices()) return program.pulled;
        if (stage == FRAGMENT && readsImage(state)) return program.reading(stack);
        if (stage == FRAGMENT && state.neutralPost()) return program.neutral.module;
        return program.modules[stage];
    }

    /** Whether the shader blends by itself, with the pixel that it reads from the image. */
    private static boolean readsImage(PipelineState state) {
        return ShaderFeatures.gammaMode(state.features()) == GammaCurve.READ;
    }

    /** The constants by their constant_id in ShaderProgram.GRADE, GammaCurve.CODE and TerrainShaders.PIXELS. */
    private static VkSpecializationInfo features(MemoryStack stack, PipelineState state) {
        int features = state.features();
        int[] constants = {
            ShaderFeatures.gradeMode(features),
            ShaderFeatures.gammaMode(features),
            state.blendSource(),
            state.blendDestination(),
            features & ShaderFeatures.SKIP_INVISIBLE,
            features & ShaderFeatures.NO_HOLES,
            ShaderFeatures.terrainBits(features)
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

    private static VkPipelineVertexInputStateCreateInfo vertexInput(MemoryStack stack, PipelineKey key) {
        var program = key.shader();
        var state = key.state();
        int used = state.pullsVertices() ? 0 : program.attributes;
        int count = Integer.bitCount(used);
        var attributes = VkVertexInputAttributeDescription.calloc(count, stack);
        var buffers = VkVertexInputBindingDescription.calloc(count, stack);
        int attributeCount = 0, bufferCount = 0, buffer = 0;
        for (int location = 0; location < LOCATIONS; location++) {
            if ((used & 1 << location) == 0) continue;
            int offset = PipelineState.at(state.vertexOffsets(), location);
            if (offset == 0) {
                int stride = PipelineState.at(state.vertexStrides(), location);
                boolean perInstance = (stride & PipelineState.PER_INSTANCE) != 0;
                buffer = location;
                buffers.get(bufferCount++)
                        .binding(buffer)
                        .stride(stride & ~PipelineState.PER_INSTANCE)
                        .inputRate(perInstance ? VK_VERTEX_INPUT_RATE_INSTANCE : VK_VERTEX_INPUT_RATE_VERTEX);
            }
            boolean integers = program.terrain && location == TERRAIN_INTEGERS;
            attributes
                    .get(attributeCount++)
                    .location(location)
                    .binding(buffer)
                    .offset(offset)
                    .format(integers ? VK_FORMAT_R32G32B32A32_UINT : PipelineState.at(state.vertexFormats(), location));
        }
        buffers.limit(bufferCount);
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
                    .srcColorBlendFactor(blendFactor(colorFactor(source)))
                    .dstColorBlendFactor(blendFactor(colorFactor(destination)))
                    .srcAlphaBlendFactor(blendFactor(alphaFactor(source)))
                    .dstAlphaBlendFactor(blendFactor(alphaFactor(destination)));
        }
        return blending.pAttachments(image);
    }

    private static int colorFactor(int factors) {
        return factors & 1023;
    }

    /** The separate factor for alpha if there is one, otherwise the one for colour. */
    private static int alphaFactor(int factors) {
        int separate = factors >> 10;
        return separate == 0 ? factors : separate - 1;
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
    static int vertexFormat(OpenGlOnVulkan.Attribute attribute) {
        if (!attribute.enabled) return VK_FORMAT_R32G32B32A32_SFLOAT;
        int width = attribute.width;
        boolean normalized = attribute.normalized;
        // Three small components have poor support, so the fourth is read as well.
        int even = width == 3 ? 4 : width;
        return switch (attribute.type) {
            case GL_FLOAT ->
                pick(
                        width,
                        VK_FORMAT_R32_SFLOAT,
                        VK_FORMAT_R32G32_SFLOAT,
                        VK_FORMAT_R32G32B32_SFLOAT,
                        VK_FORMAT_R32G32B32A32_SFLOAT);
            case GL_BYTE ->
                normalized
                        ? pick(even, VK_FORMAT_R8_SNORM, VK_FORMAT_R8G8_SNORM, 0, VK_FORMAT_R8G8B8A8_SNORM)
                        : pick(even, VK_FORMAT_R8_SSCALED, VK_FORMAT_R8G8_SSCALED, 0, VK_FORMAT_R8G8B8A8_SSCALED);
            case GL_UNSIGNED_BYTE ->
                normalized
                        ? pick(even, VK_FORMAT_R8_UNORM, VK_FORMAT_R8G8_UNORM, 0, VK_FORMAT_R8G8B8A8_UNORM)
                        : pick(even, VK_FORMAT_R8_USCALED, VK_FORMAT_R8G8_USCALED, 0, VK_FORMAT_R8G8B8A8_USCALED);
            case GL_SHORT ->
                normalized
                        ? pick(even, VK_FORMAT_R16_SNORM, VK_FORMAT_R16G16_SNORM, 0, VK_FORMAT_R16G16B16A16_SNORM)
                        : pick(
                                even,
                                VK_FORMAT_R16_SSCALED,
                                VK_FORMAT_R16G16_SSCALED,
                                0,
                                VK_FORMAT_R16G16B16A16_SSCALED);
            case GL_UNSIGNED_SHORT ->
                normalized
                        ? pick(even, VK_FORMAT_R16_UNORM, VK_FORMAT_R16G16_UNORM, 0, VK_FORMAT_R16G16B16A16_UNORM)
                        : pick(
                                even,
                                VK_FORMAT_R16_USCALED,
                                VK_FORMAT_R16G16_USCALED,
                                0,
                                VK_FORMAT_R16G16B16A16_USCALED);
            default -> throw new IllegalStateException("vertex component type " + attribute.type);
        };
    }

    private static int pick(int width, int one, int two, int three, int four) {
        return switch (width) {
            case 1 -> one;
            case 2 -> two;
            case 3 -> three;
            default -> four;
        };
    }
}
