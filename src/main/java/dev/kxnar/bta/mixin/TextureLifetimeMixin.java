package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TextureUploads;
import net.minecraft.client.render.texture.Texture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value = Texture.class, remap = false)
abstract class TextureLifetimeMixin {
    @Inject(method = "setupTexture(Ljava/awt/image/BufferedImage;ZZZ)V", at = @At("HEAD"), allow = 1)
    private void opt$allocate(CallbackInfo ci) {
        TextureUploads.reset();
    }

    @Inject(method = "delete", at = @At("HEAD"), allow = 1)
    private void opt$delete(CallbackInfoReturnable<Boolean> cir) {
        TextureUploads.reset();
    }
}
