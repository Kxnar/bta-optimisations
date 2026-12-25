package btaoptimisations.mixin.texture;

import btaoptimisations.texture.MipmapGenerator;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import net.minecraft.client.render.texture.Texture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Smaller versions of a texture for blocks that are far away, made by {@link MipmapGenerator}. */
@Mixin(value = Texture.class, remap = false)
abstract class MipmapMixin {
    @Inject(method = "generateMipmaps", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$generate(ByteBuffer buffer, BufferedImage image, int levels, boolean smooth, CallbackInfo ci) {
        boolean isPlainTexture = ((Object) this).getClass() == Texture.class && !Texture.debugMipmap;
        if (isPlainTexture && MipmapGenerator.generate(buffer, image, levels, smooth)) ci.cancel();
    }
}
