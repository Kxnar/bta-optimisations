package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ParticleClip;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.shader.*;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=Shader.class,remap=false)
abstract class ParticleProgramMixin implements ParticleClip.Program {
    @Shadow protected int vertexShader;
    @Unique private boolean opt$stockParticle;
    public boolean btaopt$billboards() { return opt$stockParticle; }

    @Inject(method="delete",at=@At("HEAD"),allow=1)
    private void opt$forget(CallbackInfo ci) { opt$stockParticle=false; }

    @Inject(method="compile",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/GL41;glDeleteShader(I)V",ordinal=0),allow=1)
    private void opt$source(ShaderProvider provider,String name,CallbackInfoReturnable<Shader> cir) {
        opt$stockParticle=false;
        if ((Object)this!=Shaders.PARTICLE || provider!=Shaders.PROVIDER_INTERNAL
                || vertexShader==0) return;
        try {
            byte[] source=GL41.glGetShaderSource(vertexShader).strip().getBytes(StandardCharsets.UTF_8);
            String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
            opt$stockParticle=hash.equals("5f72beeb163e7f0324a0502ab3d740bc9c995283575ab70049ef1242c7e8af40");
        } catch (java.security.NoSuchAlgorithmException ignored) { /* Keep all instances. */ }
    }
}
