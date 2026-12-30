package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlState.programs;
import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static dev.kxnar.bta.vulkan.VulkanRenderer.terrain;
import static org.lwjgl.vulkan.KHRPushDescriptor.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.startup.Audit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.shader.Shader;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;

/**
 * All pipelines made so far. A driver takes milliseconds for one, so as many as possible are made while the world
 * opens: those that nearly every session needs, and those that {@link PipelineHistory} remembers.
 */
final class PipelineLibrary {
    private final Map<PipelineKey, Long> pipelines = new HashMap<>();
    /** Pipelines that were made in the middle of a frame, and how long that took. */
    private long lateCount, lateNanos;

    /** VkPipelineLayout of all pipelines, see {@link ShaderBindings}. */
    long layout;

    void open() {
        try (var stack = MemoryStack.stackPush()) {
            var bindings = VkDescriptorSetLayoutBinding.calloc(ShaderBindings.IMAGE_BELOW + 1, stack);
            for (int i = 0; i < ShaderBindings.TEXTURES; i++) {
                binding(bindings, i, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_SHADER_STAGE_ALL_GRAPHICS);
            }
            for (int i = 0; i < ShaderBindings.MAX_TEXTURES; i++) {
                binding(
                        bindings,
                        ShaderBindings.TEXTURES + i,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_SHADER_STAGE_ALL_GRAPHICS);
            }
            binding(
                    bindings,
                    ShaderBindings.VERTEX_STORAGE,
                    VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_SHADER_STAGE_VERTEX_BIT);
            binding(
                    bindings,
                    ShaderBindings.DRAW_LISTS,
                    VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_SHADER_STAGE_VERTEX_BIT | (gpu.fragmentsCanStore ? VK_SHADER_STAGE_FRAGMENT_BIT : 0));
            if (gpu.canReadTarget) {
                binding(
                        bindings,
                        ShaderBindings.IMAGE_BELOW,
                        VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT,
                        VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            var out = stack.mallocLong(1);
            var setInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR)
                    .pBindings(bindings.flip());
            check(vkCreateDescriptorSetLayout(gpu.device, setInfo, null, out));
            long set = out.get(0);
            var constants = VkPushConstantRange.calloc(1, stack);
            constants.get(0).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).size(ShaderBindings.CONSTANT_BYTES);
            var layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType$Default()
                    .pSetLayouts(stack.longs(set))
                    .pPushConstantRanges(constants);
            check(vkCreatePipelineLayout(gpu.device, layoutInfo, null, out));
            layout = out.get(0);
            gpu.whenClosed(() -> {
                vkDestroyPipelineLayout(gpu.device, layout, null);
                vkDestroyDescriptorSetLayout(gpu.device, set, null);
            });
        }
    }

    private static void binding(VkDescriptorSetLayoutBinding.Buffer all, int number, int type, int stages) {
        all.get().binding(number).descriptorType(type).descriptorCount(1).stageFlags(stages);
    }

    /** The pipeline for a draw. If it is new, this frame has to wait for it, and the next session makes it early. */
    long get(ShaderProgram program, PipelineState state) {
        if (state.equals(program.lastState)) return program.lastPipeline;
        var key = new PipelineKey(program, state);
        Long pipeline = pipelines.get(key);
        if (pipeline == null) {
            long start = System.nanoTime();
            pipeline = make(key);
            lateNanos += System.nanoTime() - start;
            lateCount++;
            PipelineHistory.add(key);
            if (PROFILE || Audit.ON) System.out.println("New pipeline: " + program.name + " " + state);
        }
        program.lastState = state;
        return program.lastPipeline = pipeline;
    }

    private long make(PipelineKey key) {
        try (var stack = MemoryStack.stackPush()) {
            long pipeline = PipelineBuilder.build(stack, key, layout);
            pipelines.put(key, pipeline);
            return pipeline;
        }
    }

    private void prepare(ShaderProgram program, List<PipelineState> states) {
        if (program == null) return;
        for (var state : states) {
            var key = new PipelineKey(program, state);
            if (!pipelines.containsKey(key)) make(key);
        }
    }

    /** Makes the pipelines that are likely to be needed, while a world opens. */
    void prepareForWorld() {
        if (VulkanWindow.width == 0) return;
        CloudRenderer.link();
        prepareRemembered();

        int windowColor = VK_FORMAT_B8G8R8A8_UNORM;
        int offscreenColor = VK_FORMAT_R8G8B8A8_UNORM;
        int depth = VulkanWindow.depthFormat();
        boolean fastColours = "fast".equals(System.getProperty("btaopt.colours"));
        boolean exactPost = !fastColours && GameSettings.GAMMA.value != 0.5f;
        int worldColor = exactPost ? offscreenColor : windowColor;
        var common = exactPost
                ? CommonPipelines.offscreen(offscreenColor, depth)
                : new CommonPipelines(windowColor, depth, GammaCurve.active && GammaCurve.isReadable);
        boolean noMipmaps = GameSettings.MIPMAP_LEVELS.value == 0;

        prepare(LateBackground.program, List.of(PipelineState.background(worldColor, depth)));
        prepare(terrain.occlusionTest, List.of(PipelineState.occlusionTest(worldColor, depth)));
        prepare(terrainProgram(), common.terrain(noMipmaps));
        prepare(CloudRenderer.layer, common.clouds());
        prepare(CloudRenderer.walls, common.clouds());
        // The numbers are the shaders' vertex attributes, with one bit for each location.
        prepare(linked(Shaders.COLOR_WORLD, 0b11011), common.sky());
        var lines = linked(Shaders.LINES, 0b11);
        if (lines != null && lines.modules[ShaderProgram.GEOMETRY] != 0) prepare(lines, common.lines());
        prepare(linked(Shaders.ENTITY, 0b1111), common.entities());
        prepare(linked(Shaders.PARTICLE, 0b1111111), common.particles());
        prepare(linked(Shaders.WORLD, 0b11111), common.world());
        prepare(linked(Shaders.ITEM, 0b11111), common.items());
        prepare(linked(Shaders.INTERFACE, 0b111), common.interfaceElements());
        if (exactPost) preparePost(offscreenColor, windowColor, depth);
    }

    private void preparePost(int offscreenColor, int windowColor, int depth) {
        int finalFeatures = GameSettings.GAMMA.value == 1.0f ? ShaderFeatures.SQRT_GAMMA : 0;
        for (var program : List.copyOf(programs.values())) {
            var replacement = program.postReplacement;
            if (replacement instanceof PostShaders.World) {
                var state = PipelineState.into(offscreenColor, depth)
                        .frontFace(0)
                        .withoutDepthTest()
                        .pullsVertices()
                        .build();
                prepare(replacement.program(), List.of(state));
            } else if (replacement instanceof PostShaders.Final) {
                var state = PipelineState.into(windowColor, 0)
                        .frontFace(0)
                        .withoutDepthTest()
                        .pullsVertices()
                        .features(finalFeatures)
                        .build();
                prepare(replacement.program(), List.of(state));
            }
        }
    }

    /** What earlier sessions needed. The driver has most of it on disk. */
    private void prepareRemembered() {
        for (var program : List.copyOf(programs.values())) {
            for (var variant = program; variant != null; variant = variant.terrainReplacement) {
                prepareRememberedProgram(variant);
            }
            if (program.postReplacement != null) prepareRememberedProgram(program.postReplacement.program());
        }
        prepareRememberedProgram(LateBackground.program);
        prepareRememberedProgram(terrain.occlusionTest);
        prepareRememberedProgram(CloudRenderer.layer);
        prepareRememberedProgram(CloudRenderer.walls);
    }

    private void prepareRememberedProgram(ShaderProgram program) {
        if (program == null || program.modules[ShaderProgram.FRAGMENT] == 0) return;
        for (var recipe : PipelineHistory.of(program.identity)) prepare(program, List.of(recipe.state()));
    }

    /** BTA's program for this shader, if it is linked and has exactly these vertex attributes. */
    private static ShaderProgram linked(Shader shader, int locations) {
        if (shader == null) return null;
        var program = programs.get(shader.id());
        boolean isLinked = program != null && program.modules[ShaderProgram.VERTEX] != 0;
        return isLinked && program.vertexLocations == locations ? program : null;
    }

    /** Our own terrain shader, or null while BTA's is not linked or a texture pack has replaced it. */
    private static ShaderProgram terrainProgram() {
        for (var program : programs.values()) {
            if (program.terrainReplacement != null) return program.terrainReplacement;
        }
        return null;
    }

    /** Forgets all pipelines of this program. */
    void drop(ShaderProgram program) {
        var post = program.postReplacement == null ? null : program.postReplacement.program();
        dropIf(owner -> owner == program || owner == program.terrainReplacement || owner == post);
    }

    private void dropIf(Predicate<ShaderProgram> condition) {
        pipelines.entrySet().removeIf(entry -> {
            var program = entry.getKey().shader();
            if (!condition.test(program)) return false;
            program.lastState = null;
            long pipeline = entry.getValue();
            submissions.whenDone(() -> vkDestroyPipeline(gpu.device, pipeline, null));
            return true;
        });
    }

    void close() {
        dropIf(program -> true);
    }

    String statistics() {
        return lateCount + " pipelines made during frames, in " + lateNanos / 1_000_000 + " ms";
    }
}
