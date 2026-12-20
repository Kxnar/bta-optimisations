package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ParticleClip;
import java.nio.ByteBuffer;
import net.minecraft.client.render.renderer.*;
import net.minecraft.client.render.tessellator.TessellatorParticleShader;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=TessellatorParticleShader.class,remap=false)
abstract class ParticleClipMixin {
    @Shadow private ByteBuffer buffer;
    @Shadow private int count;
    @Unique private final ParticleClip opt$clip=new ParticleClip();
    @Unique private static final boolean opt$auditClip=Boolean.getBoolean("btaopt.audit");

    @Inject(method="drawParticles",at=@At(value="INVOKE",target=
            "Lorg/lwjgl/opengl/GL41;glBindVertexArray(I)V",ordinal=0),allow=1)
    private void opt$compact(CallbackInfo ci) {
        if (count<64 || GLRenderer.getShader()!=Shaders.PARTICLE
                || !(Shaders.PARTICLE instanceof ParticleClip.Program p) || !p.btaopt$billboards()) return;
        int kept=opt$clip.compact(buffer,count,GLRenderer.projectionM4f(),GLRenderer.viewM4f(),GLRenderer.modelM4f());
        if (opt$auditClip && kept<count) System.out.println("AUDIT clipped billboards="+(count-kept));
        count=kept;
    }
}
