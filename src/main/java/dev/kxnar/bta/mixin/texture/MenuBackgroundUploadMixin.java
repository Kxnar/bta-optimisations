package dev.kxnar.bta.mixin.texture;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.texture.MenuBackgroundPixels;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import net.minecraft.client.gui.MainMenuBackground;
import net.minecraft.client.util.helper.Buffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Upload both backgrounds in the original draw and RNG order. */
@Mixin(value = MainMenuBackground.class, remap = false)
abstract class MenuBackgroundUploadMixin {
    @WrapMethod(method = "loadRandomBackground")
    private @Coerce Object opt$wrapLoad(Operation<Object> original) {
        MenuBackgroundPixels.enter();
        try {
            return original.call();
        } finally {
            MenuBackgroundPixels.exit();
        }
    }

    @Redirect(
            method = "loadRandomBackground",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/util/helper/Buffer;put(Ljava/awt/image/BufferedImage;)V"),
            allow = 1)
    private void opt$stage(BufferedImage image) {
        if (!MenuBackgroundPixels.stage(image, Buffer.buffer)) Buffer.put(image);
    }

    @Redirect(
            method = "loadRandomBackground",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL41;glTexImage2D(IIIIIIIILjava/nio/ByteBuffer;)V"),
            allow = 1)
    private void opt$upload(
            int target,
            int level,
            int internalFormat,
            int width,
            int height,
            int border,
            int format,
            int type,
            ByteBuffer pixels) {
        MenuBackgroundPixels.upload(target, level, internalFormat, width, height, border, format, type, pixels);
    }
}
