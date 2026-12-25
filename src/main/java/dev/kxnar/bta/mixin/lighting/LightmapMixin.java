package dev.kxnar.bta.mixin.lighting;

import dev.kxnar.bta.texture.TextureUploads;
import java.nio.ByteBuffer;
import net.minecraft.client.render.LightmapHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = LightmapHelper.class, remap = false)
abstract class LightmapMixin {
    @Shadow
    public int lightmapTexture;

    @Inject(
            method = "setLightmapTextureData",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL41;glTexImage2D(IIIIIIIIJ)V"),
            allow = 1)
    private void opt$allocated(CallbackInfo ci) {
        TextureUploads.reset();
    }

    @Redirect(
            method = "setLightmapTextureData",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lorg/lwjgl/opengl/GL41;glTexSubImage2D(IIIIIIIILjava/nio/ByteBuffer;)V"),
            allow = 1)
    private void opt$upload(
            int target, int level, int x, int y, int w, int h, int format, int type, ByteBuffer pixels) {
        TextureUploads.submit(lightmapTexture, true, target, level, x, y, w, h, format, type, pixels);
    }
}
