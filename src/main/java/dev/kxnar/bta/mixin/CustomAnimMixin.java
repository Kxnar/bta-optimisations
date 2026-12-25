package dev.kxnar.bta.mixin;

import java.awt.image.*;
import net.minecraft.client.render.dynamictexture.DynamicTextureCustom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

/** Fast direct DataBufferInt reads when unpacking animated texture frames. */
@Mixin(value = DynamicTextureCustom.class, remap = false)
abstract class CustomAnimMixin {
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
