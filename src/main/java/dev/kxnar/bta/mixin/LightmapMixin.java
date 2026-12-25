package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TextureUploads;
import java.nio.ByteBuffer;
import net.minecraft.client.render.LightmapHelper;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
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
