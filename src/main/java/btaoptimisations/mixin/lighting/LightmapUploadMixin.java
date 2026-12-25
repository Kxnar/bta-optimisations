package btaoptimisations.mixin.lighting;

import btaoptimisations.texture.TextureUploads;
import java.nio.ByteBuffer;
import net.minecraft.client.render.LightmapHelper;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** BTA uploads the lightmap in every frame. It only changes with the time of day and flickering light. */
@Mixin(value = LightmapHelper.class, remap = false)
abstract class LightmapUploadMixin {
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
            int target, int level, int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
        boolean isWholeLightmap = target == GL41.GL_TEXTURE_2D
                && (level | x | y) == 0
                && format == GL41.GL_RGBA
                && type == GL41.GL_UNSIGNED_BYTE
                && pixels.remaining() == width * height * 4;
        if (isWholeLightmap) TextureUploads.uploadLightmap(lightmapTexture, width, height, pixels);
        else GL41.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
    }
}
