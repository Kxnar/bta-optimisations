package dev.kxnar.bta.mixin;

import dev.kxnar.bta.UniformValues;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.shader.Shader;
import org.joml.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

/** The stock global setters own these names. Keep every argument evaluation, including world time. */
@Mixin(value=GLRenderer.class,remap=false)
abstract class UniformMixin {
    @org.spongepowered.asm.mixin.Unique private static final String SHADER="Lnet/minecraft/client/render/shader/Shader;";

    @Redirect(method="render(IIIILnet/minecraft/client/render/renderer/DrawMode;)V",at=@At(value="INVOKE",
            target=SHADER+"bind()V"),allow=1)
    private static void opt$bindOnce(Shader shader) {
        // globalSetUniforms immediately binds the same program. Keep virtual callbacks for subclasses.
        if (UniformValues.of(shader)==null) shader.bind();
    }

    @Redirect(method="globalSetUniforms",at=@At(value="INVOKE",target=SHADER+"uniformFloat(Ljava/lang/String;F)V"),require=7,allow=7)
    private static void opt$float(Shader shader,String name,float x) {
        UniformValues cache=UniformValues.of(shader);
        if (cache==null || !cache.unchanged(shader,name,x,0,0,0)) shader.uniformFloat(name,x);
    }

    @Redirect(method="globalSetUniforms",at=@At(value="INVOKE",target=SHADER+"uniformVec2f(Ljava/lang/String;FF)V"),allow=1)
    private static void opt$pair(Shader shader,String name,float x,float y) {
        UniformValues cache=UniformValues.of(shader);
        if (cache==null || !cache.unchanged(shader,name,x,y,0,0)) shader.uniformVec2f(name,x,y);
    }

    @Redirect(method="globalSetUniforms",at=@At(value="INVOKE",target=SHADER+"uniformVec4f(Ljava/lang/String;FFFF)V"),require=4,allow=4)
    private static void opt$color(Shader shader,String name,float x,float y,float z,float w) {
        UniformValues cache=UniformValues.of(shader);
        if (cache==null || !cache.unchanged(shader,name,x,y,z,w)) shader.uniformVec4f(name,x,y,z,w);
    }

    @Redirect(method="globalSetUniforms",at=@At(value="INVOKE",target=SHADER+"uniformVec4f(Ljava/lang/String;Lorg/joml/Vector4fc;)V"),require=7,allow=7)
    private static void opt$light(Shader shader,String name,Vector4fc value) {
        UniformValues cache=UniformValues.of(shader);
        if (cache==null || !cache.unchanged(shader,name,value.x(),value.y(),value.z(),value.w()))
            shader.uniformVec4f(name,value);
    }

    @Redirect(method="globalSetUniforms",at=@At(value="INVOKE",target=SHADER+"uniformMat4f(Ljava/lang/String;Lorg/joml/Matrix4fc;)V"),require=3,allow=3)
    private static void opt$matrix(Shader shader,String name,Matrix4fc matrix) {
        UniformValues cache=UniformValues.of(shader);
        if (cache==null || !cache.unchanged(shader,name,matrix)) shader.uniformMat4f(name,matrix);
    }
}
