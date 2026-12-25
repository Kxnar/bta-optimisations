package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.texture.PixelCopy;
import java.awt.image.BufferedImage;
import net.minecraft.client.util.helper.Buffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Buffer.class, remap = false)
abstract class ImageUploadMixin {
    @Inject(method = "put(Ljava/awt/image/BufferedImage;)V", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void opt$upload(BufferedImage image, CallbackInfo ci) {
        if (image.getClass() != BufferedImage.class || image.getWidth() < 16 || image.getHeight() < 16) return;
        Buffer.checkBufferSize(image.getWidth() * image.getHeight() * 4);
        Buffer.reset();
        PixelCopy.write(image, Buffer.buffer);
        ci.cancel();
    }
}
