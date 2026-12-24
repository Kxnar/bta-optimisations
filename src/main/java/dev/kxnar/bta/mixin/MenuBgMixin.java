package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.MenuPixels;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import net.minecraft.client.gui.MainMenuBackground;
import net.minecraft.client.util.helper.Buffer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/** Upload both backgrounds in the original draw and RNG order. */
@Mixin(value = MainMenuBackground.class, remap = false)
abstract class MenuBgMixin {
    @WrapMethod(method = "loadRandomBackground")
    private @Coerce Object opt$wrapLoad(Operation<Object> original) {
        MenuPixels.enter();
        try {
            return original.call();
        } finally {
            MenuPixels.exit();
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
        if (!MenuPixels.stage(image, Buffer.buffer)) Buffer.put(image);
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
        MenuPixels.upload(target, level, internalFormat, width, height, border, format, type, pixels);
    }
}
