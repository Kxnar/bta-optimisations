package dev.kxnar.bta.mixin.vulkan;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.vulkan.MaterialUniforms;
import dev.kxnar.bta.vulkan.OpenGlOnVulkan;
import net.minecraft.client.render.FogManager;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.shader.Shader;
import net.minecraft.client.render.uniform.UniformBlockManager;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(value = GLRenderer.class, remap = false)
abstract class MaterialUniformsMixin {
    @Shadow
    @Final
    private static GLRenderer instance;

    @Shadow
    @Final
    private FogManager.FogState currentFogState;

    @Shadow
    private boolean fogStateDirty;

    @Shadow
    private boolean viewProjMatDirty;

    @Shadow
    @Final
    private static Matrix4f matBuf;

    // The ordinary shader path is static. Wrap it without a per-draw
    // cancellable callback. Keep both projection inverses, block offsets,
    // dirty flags and fog publication in their original order.
    @WrapMethod(method = "globalSetUniforms")
    private static void opt$material(Shader shader, Operation<Void> original) {
        MaterialUniforms layout =
                shader.getClass() == Shader.class && shader.isEnabled() ? MaterialUniforms.get(shader.id()) : null;
        if (layout == null) {
            original.call(shader);
            return;
        }
        shader.bind();
        var self = (MaterialUniformsMixin) (Object) instance;
        if (self.viewProjMatDirty) {
            var block = UniformBlockManager.BLOCK_MATRICES;
            OpenGlOnVulkan.bindBuffer(35345, block.ubo);
            block.adapter.bufferData(GLRenderer.projectionM4f(), 0, block.buffer);
            block.adapter.bufferData(GLRenderer.projectionM4f().invert(matBuf), 64, block.buffer);
            block.adapter.bufferData(GLRenderer.viewM4f(), 128, block.buffer);
            block.adapter.bufferData(GLRenderer.viewM4f().invert(matBuf), 192, block.buffer);
            OpenGlOnVulkan.bufferSubData(35345, 0, block.buffer);
            OpenGlOnVulkan.bindBuffer(35345, 0);
            self.viewProjMatDirty = false;
        }
        layout.upload();
        if (self.fogStateDirty) {
            var block = UniformBlockManager.BLOCK_FOG_STATE;
            OpenGlOnVulkan.bindBuffer(35345, block.ubo);
            OpenGlOnVulkan.bufferSubData(
                    35345, 0, block.adapter.bufferData(self.currentFogState, 0, block.buffer.clear()));
            OpenGlOnVulkan.bindBuffer(35345, 0);
            self.fogStateDirty = false;
        }
    }
}
