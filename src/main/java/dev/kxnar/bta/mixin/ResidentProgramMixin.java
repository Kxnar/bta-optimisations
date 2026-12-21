package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.*;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.shader.*;
import org.joml.Matrix4fc;
import org.joml.Vector4fc;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=Shader.class,remap=false)
abstract class ResidentProgramMixin {
    @Shadow protected int program;
    @Shadow protected int vertexShader;
    @Unique private String opt$vertex;
    @Unique private boolean opt$installed;
    @Unique private ResidentTerrain.UniformCache opt$cache;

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
        opt$cache=null;
        if (opt$installed && Shaders.TERRAIN.isEnabled()) {
            ResidentTerrain.link(Shaders.TERRAIN.id());
            if (((Object)this).getClass()==Shader.class) opt$cache=ResidentTerrain.uniforms();
        }
    }

    @Inject(method="delete",at=@At("HEAD"))
    private void opt$unlink(CallbackInfo ci) {
        if (opt$installed) ResidentTerrain.unlink();
        opt$installed=false;
        opt$vertex=null;
        opt$cache=null;
    }

    @Inject(method="bind",at=@At("RETURN"),allow=1)
    private void opt$bound(CallbackInfo ci) {
        ResidentTerrain.programBound(program);
    }

    @Inject(method="unbind",at=@At("RETURN"),allow=1)
    private void opt$unbound(CallbackInfo ci) {
        ResidentTerrain.programBound(0);
    }

    @Inject(method="uniformFloat(Ljava/lang/String;F)V",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$uFloat(String name,float value,CallbackInfo ci) {
        var c=opt$cache;
        if (c!=null && c==ResidentTerrain.uniforms() && c.setFloat(name,value)) ci.cancel();
    }

    @Inject(method="uniformVec2f(Ljava/lang/String;FF)V",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$uVec2(String name,float x,float y,CallbackInfo ci) {
        var c=opt$cache;
        if (c!=null && c==ResidentTerrain.uniforms() && c.setVec2(name,x,y)) ci.cancel();
    }

    @Inject(method="uniformVec4f(Ljava/lang/String;FFFF)V",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$uVec4(String name,float x,float y,float z,float w,CallbackInfo ci) {
        var c=opt$cache;
        if (c!=null && c==ResidentTerrain.uniforms() && c.setVec4(name,x,y,z,w)) ci.cancel();
    }

    @Inject(method="uniformVec4f(Ljava/lang/String;Lorg/joml/Vector4fc;)V",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$uVec4Obj(String name,Vector4fc v,CallbackInfo ci) {
        var c=opt$cache;
        if (c!=null && c==ResidentTerrain.uniforms() && c.setVec4(name,v.x(),v.y(),v.z(),v.w())) ci.cancel();
    }

    @Inject(method="uniformMat4f(Ljava/lang/String;Lorg/joml/Matrix4fc;)V",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$uMat4(String name,Matrix4fc matrix,CallbackInfo ci) {
        var c=opt$cache;
        if (c!=null && c==ResidentTerrain.uniforms() && c.setMat4(name,matrix)) ci.cancel();
    }
}
