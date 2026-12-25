package btaoptimisations.mixin.texture;

import btaoptimisations.texture.AnimationScheduler;
import java.util.Arrays;
import net.minecraft.client.render.dynamictexture.DynamicTextureCustom;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The next picture of an animated texture, which is one of its frames or a mix of two. All frames of a layer
 * are one after the other in an array, so a frame can be copied as a whole. BTA does it pixel by pixel.
 */
@Mixin(value = DynamicTextureCustom.class, remap = false)
abstract class AnimationFrameMixin implements AnimationScheduler.Trackable {
    @Shadow
    @Final
    protected byte[][] frameData;

    @Shadow
    @Final
    protected int frameCount;

    /** Whether the picture has changed since {@link #btaopt$clearDirty}. */
    @Unique
    private boolean opt$dirty;

    /** The size of a frame in bytes, or 0 if this texture is not as we expect. Negative until it is known. */
    @Unique
    private int opt$frameBytes = -1;

    /** Layers that are empty in all frames. Most textures only have colours, and do not glow for example. */
    @Unique
    private boolean[] opt$empty;

    @Override
    public void btaopt$clearDirty() {
        opt$dirty = false;
    }

    @Override
    public boolean btaopt$dirty() {
        return opt$dirty;
    }

    @Unique
    private boolean opt$usable(int frame) {
        if (opt$frameBytes < 0) opt$measure();
        return opt$frameBytes > 0 && frame >= 0 && frame < frameCount;
    }

    @Unique
    private void opt$measure() {
        opt$frameBytes = 0;
        var self = (DynamicTextureCustom) (Object) this;
        if (self.getClass() != DynamicTextureCustom.class) return;
        int bytes = self.targetTexture.width * self.targetTexture.height * 4;
        opt$empty = new boolean[frameData.length];
        for (int layer = 0; layer < frameData.length; layer++) {
            byte[] frames = frameData[layer], picture = self.getImageData(layer);
            if (frames.length != bytes * frameCount || picture.length != bytes) return;
            opt$empty[layer] = Arrays.equals(frames, new byte[frames.length]);
            if (opt$empty[layer]) Arrays.fill(picture, (byte) 0);
        }
        opt$frameBytes = bytes;
    }

    @Inject(method = "transferFrame", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$copy(int frame, CallbackInfo ci) {
        opt$dirty = true;
        if (!opt$usable(frame)) return;
        ci.cancel();
        var self = (DynamicTextureCustom) (Object) this;
        for (int layer = 0; layer < frameData.length; layer++)
            if (!opt$empty[layer])
                System.arraycopy(frameData[layer], frame * opt$frameBytes, self.getImageData(layer), 0, opt$frameBytes);
    }

    @Inject(method = "transferBlendedFrame", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$blend(int first, int second, float secondShare, CallbackInfo ci) {
        opt$dirty = true;
        if (!(secondShare > 0 && secondShare < 1) || !opt$usable(first) || !opt$usable(second)) return;
        ci.cancel();
        var self = (DynamicTextureCustom) (Object) this;
        float firstShare = 1 - secondShare;
        int firstStart = first * opt$frameBytes, secondStart = second * opt$frameBytes;
        for (int layer = 0; layer < frameData.length; layer++) {
            if (opt$empty[layer]) continue;
            byte[] frames = frameData[layer], picture = self.getImageData(layer);
            for (int i = 0; i < opt$frameBytes; i++)
                picture[i] = (byte) (int)
                        ((frames[firstStart + i] & 0xFF) * firstShare + (frames[secondStart + i] & 0xFF) * secondShare);
        }
    }
}
