package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.*;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.shader.*;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=Shader.class,remap=false)
abstract class ResidentProgramMixin {
    @Shadow protected int vertexShader;
    @Unique private String opt$vertex;
    @Unique private boolean opt$installed;

    @Redirect(method="compile",at=@At(value="INVOKE",target=
            "Lorg/lwjgl/opengl/GL41;glShaderSource(ILjava/lang/CharSequence;)V"),require=2,allow=2)
    private void opt$source(int shader,CharSequence source,ShaderProvider provider,String name) {
        if ((Object)this==Shaders.TERRAIN && provider==Shaders.PROVIDER_INTERNAL && name.equals("terrain")) {
            if (shader==vertexShader) opt$vertex=source.toString();
            else if (opt$vertex!=null && DrawShaders.install(vertexShader,shader,opt$vertex,source.toString())) {
                opt$installed=true;
                return;
            }
        }
        GL41.glShaderSource(shader,source);
    }

    @Inject(method="compile",at=@At("RETURN"))
    private void opt$link(ShaderProvider provider,String name,CallbackInfoReturnable<Shader> cir) {
        opt$vertex=null;
        if (opt$installed && Shaders.TERRAIN.isEnabled()) ResidentTerrain.link(Shaders.TERRAIN.id());
    }

    @Inject(method="delete",at=@At("HEAD"))
    private void opt$unlink(CallbackInfo ci) {
        if (opt$installed) ResidentTerrain.unlink();
        opt$installed=false;
        opt$vertex=null;
    }
}
