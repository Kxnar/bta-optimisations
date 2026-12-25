package btaoptimisations.mixin.texture;

import btaoptimisations.texture.Picture;
import java.awt.image.BufferedImage;
import net.minecraft.client.render.dynamictexture.DynamicTextureCustom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** BTA cuts the pictures of an animated texture out of its image pixel by pixel. This makes each pixel faster. */
@Mixin(value = DynamicTextureCustom.class, remap = false)
abstract class AnimationUnpackMixin {
    @Redirect(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;getRGB(II)I"),
            allow = 1)
    private int opt$pixel(BufferedImage image, int x, int y) {
        int[] pixels = Picture.pixelsOf(image);
        return pixels != null && x < image.getWidth() ? pixels[y * image.getWidth() + x] : image.getRGB(x, y);
    }
}
