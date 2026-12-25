package btaoptimisations.mixin.texture;

import btaoptimisations.texture.TextureUploads;
import net.minecraft.client.render.texture.Texture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Once a texture is replaced or deleted, {@link TextureUploads} must not rely on what it knows about it. */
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
