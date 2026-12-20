package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Pixels;
import java.awt.image.BufferedImage;
import net.minecraft.client.util.helper.Buffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=Buffer.class, remap=false)
abstract class PixelsMixin {
    @Inject(method="put(Ljava/awt/image/BufferedImage;)V", at=@At("HEAD"), cancellable=true, allow=1)
    private static void opt$upload(BufferedImage image, CallbackInfo ci) {
        if (image.getClass() != BufferedImage.class || image.getType() != BufferedImage.TYPE_INT_ARGB
                || image.getWidth() < 16 || image.getHeight() < 16) return;
        Buffer.checkBufferSize(image.getWidth() * image.getHeight() * 4);
        Buffer.reset();
        Pixels.write(image, Buffer.buffer);
        ci.cancel();
    }
}
