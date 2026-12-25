package btaoptimisations.mixin.texture;

import btaoptimisations.texture.Picture;
import java.awt.image.BufferedImage;
import net.minecraft.client.util.helper.Buffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Puts an image into the buffer for OpenGL as a whole. BTA does it pixel by pixel. */
@Mixin(value = Buffer.class, remap = false)
abstract class ImageUploadMixin {
    @Inject(method = "put(Ljava/awt/image/BufferedImage;)V", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void opt$put(BufferedImage image, CallbackInfo ci) {
        Buffer.checkBufferSize(image.getWidth() * image.getHeight() * 4);
        Picture.writeRgba(image, Buffer.buffer);
        ci.cancel();
    }
}
