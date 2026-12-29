package dev.kxnar.bta.mixin.texture;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.kxnar.bta.texture.ShaderSources;
import net.minecraft.client.render.shader.ShaderProviderInternal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Both OpenGL and Vulkan get BTA's own fullscreen shaders here, before compilation. */
@Mixin(value = ShaderProviderInternal.class, remap = false)
abstract class FullscreenShaderMixin {
    @ModifyReturnValue(method = "getShaderSource", at = @At(value = "RETURN", ordinal = 0), allow = 1)
    private String opt$fullscreen(String source, String path) {
        return ShaderSources.fullscreen(path, source);
    }
}
