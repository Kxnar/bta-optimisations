package btaoptimisations.mixin.vulkan;

import btaoptimisations.startup.Audit;
import btaoptimisations.vulkan.OpenGlOnVulkan;
import btaoptimisations.vulkan.StandardUniforms;
import net.minecraft.client.render.FogManager;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.shader.Shader;
import net.minecraft.client.render.uniform.UniformBlockManager;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Has {@link StandardUniforms} set the uniforms for each draw. BTA has already set the camera's matrices by then. */
@Mixin(value = GLRenderer.class, remap = false)
abstract class StandardUniformsMixin {
    @Shadow
    @Final
    private static GLRenderer instance;

    @Shadow
    @Final
    private FogManager.FogState currentFogState;

    @Shadow
    private boolean fogStateDirty;

    @Inject(
            method = "globalSetUniforms",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/render/shader/Shader;"
                                    + "uniformMat4f(Ljava/lang/String;Lorg/joml/Matrix4fc;)V",
                            ordinal = 0),
            cancellable = true,
            allow = 1)
    private static void opt$setDirectly(Shader shader, CallbackInfo ci) {
        if (shader.getClass() != Shader.class || !StandardUniforms.set()) return;
        ((StandardUniformsMixin) (Object) instance).opt$uploadFog();
        ci.cancel();
    }

    /** As BTA does it halfway through its own uniforms. */
    @Unique
    private void opt$uploadFog() {
        if (!fogStateDirty) return;
        fogStateDirty = false;
        var block = UniformBlockManager.BLOCK_FOG_STATE;
        block.adapter.bufferData(currentFogState, 0, block.buffer.clear());
        OpenGlOnVulkan.bindBuffer(GL41.GL_UNIFORM_BUFFER, block.ubo);
        OpenGlOnVulkan.bufferSubData(GL41.GL_UNIFORM_BUFFER, 0, block.buffer);
        OpenGlOnVulkan.bindBuffer(GL41.GL_UNIFORM_BUFFER, 0);
    }

    @Inject(method = "globalSetUniforms", at = @At("RETURN"))
    private static void opt$compare(Shader shader, CallbackInfo ci) {
        if (Audit.ON) StandardUniforms.compareWithBta();
    }
}
