package dev.kxnar.bta.mixin;

import dev.kxnar.bta.vk.Commands;
import dev.kxnar.bta.vk.Materials;
import net.minecraft.client.render.FogManager;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.shader.Shader;
import net.minecraft.client.render.uniform.UniformBlockManager;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=GLRenderer.class,remap=false)
abstract class FrameMaterials {
    @Shadow @Final private static GLRenderer instance;
    @Shadow @Final private FogManager.FogState currentFogState;
    @Shadow private boolean fogStateDirty;

    // Leave binding and projection block publication with BTA. The remainder
    // has no callbacks on the exact internal Shader implementation.
    @Inject(method="globalSetUniforms",at=@At(value="INVOKE",ordinal=0,
            target="Lnet/minecraft/client/render/shader/Shader;uniformMat4f(Ljava/lang/String;Lorg/joml/Matrix4fc;)V"),
            cancellable=true,allow=1)
    private static void opt$material(Shader shader,CallbackInfo ci) {
        if (shader.getClass()!=Shader.class || !shader.isEnabled() || !Materials.upload()) return;
        var self=(FrameMaterials)(Object)instance;
        if (self.fogStateDirty) {
            var block=UniformBlockManager.BLOCK_FOG_STATE;
            Commands.bindBuffer(35345,block.ubo);
            Commands.bufferSubData(35345,0,block.adapter.bufferData(self.currentFogState,0,block.buffer.clear()));
            Commands.bindBuffer(35345,0);
            self.fogStateDirty=false;
        }
        ci.cancel();
    }
}
