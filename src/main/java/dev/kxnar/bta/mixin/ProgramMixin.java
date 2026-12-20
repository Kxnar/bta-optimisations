package dev.kxnar.bta.mixin;

import dev.kxnar.bta.UniformValues;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.shader.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=Shader.class,remap=false)
abstract class ProgramMixin implements UniformValues.Source {
    @Unique private UniformValues opt$values;
    @Override public UniformValues btaopt$uniforms() { return opt$values; }

    @Inject(method="delete",at=@At("HEAD"),allow=1)
    private void opt$unlink(CallbackInfo ci) {
        opt$values=null;
    }

    @Inject(method="compile",at=@At("RETURN"))
    private void opt$link(ShaderProvider provider,String name,CallbackInfoReturnable<Shader> ci) {
        Shader self=(Shader)(Object)this;
        opt$values=null;
        if (self.getClass()==Shader.class && self.isEnabled() && provider==Shaders.PROVIDER_INTERNAL
                && Shaders.SHADER_MAP.get(name)==self && Minecraft.getMinecraft().texturePackList.selectedPacks.isEmpty())
            opt$values=new UniformValues();
    }
}
