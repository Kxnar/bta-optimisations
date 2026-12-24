package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.texture.MipmapGenerator;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.nio.ByteBuffer;
import net.minecraft.client.render.texture.Texture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces column-major boxed mipmap generation with a bit-exact linear generator
 * and content-addressed disk pyramid cache; keeps the fast pixel redirect as fallback.
 */
@Mixin(value = Texture.class, remap = false)
abstract class MipmapMixin {
    @Shadow
    public abstract int getTextureType();

    @Inject(method = "generateMipmaps", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$generateFast(ByteBuffer buffer, BufferedImage image, int levels, boolean smooth, CallbackInfo ci) {
        if (((Object) this).getClass() == Texture.class
                && !Texture.debugMipmap
                && this.getTextureType() == 3553
                && MipmapGenerator.generate(3553, buffer, image, levels, smooth)) {
            ci.cancel();
        }
    }

    @Redirect(
            method = "generateMipmaps",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;getRGB(II)I"),
            allow = 1)
    private int opt$pixel(BufferedImage image, int x, int y) {
        if (image.getClass() == BufferedImage.class && image.getType() == BufferedImage.TYPE_INT_ARGB) {
            var raster = image.getRaster();
            if (raster.getDataBuffer() instanceof DataBufferInt data
                    && raster.getSampleModel() instanceof SinglePixelPackedSampleModel sample)
                return data.getElem(
                        sample.getOffset(x - raster.getSampleModelTranslateX(), y - raster.getSampleModelTranslateY()));
        }
        return image.getRGB(x, y);
    }
}
