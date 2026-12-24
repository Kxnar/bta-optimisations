package dev.kxnar.bta.mixin.texture;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import net.minecraft.client.render.dynamictexture.DynamicTextureCustom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Fast direct DataBufferInt reads when unpacking animated texture frames. */
@Mixin(value = DynamicTextureCustom.class, remap = false)
abstract class AnimationUnpackMixin {
    @Redirect(
            method = "<init>",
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
