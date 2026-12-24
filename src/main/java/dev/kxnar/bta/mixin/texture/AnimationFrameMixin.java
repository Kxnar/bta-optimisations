package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.texture.AnimationScheduler;
import java.util.Arrays;
import net.minecraft.client.render.dynamictexture.DynamicTextureCustom;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The stock sheet is already split into contiguous RGBA frames for each atlas layer. */
@Mixin(value = DynamicTextureCustom.class, remap = false)
abstract class AnimationFrameMixin implements AnimationScheduler.Trackable {
    @Shadow
    @Final
    protected byte[][] frameData;

    @Shadow
    @Final
    protected int frameCount;

    @Unique
    private static final boolean opt$auditFrames = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$copies, opt$blends;

    @Unique
    private boolean opt$dirty;

    @Unique
    private int opt$zeroMask = -1;

    @Override
    public void btaopt$clearDirty() {
        opt$dirty = false;
    }

    @Override
    public boolean btaopt$dirty() {
        return opt$dirty;
    }

    @Unique
    private int opt$stride(DynamicTextureCustom target, int first, int second) {
        if (target.getClass() != DynamicTextureCustom.class
                || first < 0
                || second < 0
                || first >= frameCount
                || second >= frameCount) return 0;
        IconCoordinate icon = target.targetTexture;
        if (icon.getClass() != IconCoordinate.class
                || icon.width <= 0
                || icon.height <= 0
                || icon.parentAtlas.layerCount != frameData.length) return 0;
        long pixels = (long) icon.width * icon.height;
        if (pixels > Integer.MAX_VALUE / 4) return 0;
        int bytes = (int) pixels * 4;
        for (int i = 0; i < frameData.length; i++) {
            if (frameData[i] == null
                    || frameData[i].length != (long) bytes * frameCount
                    || target.getImageData(i) == null
                    || target.getImageData(i).length != bytes) return 0;
        }
        if (opt$zeroMask < 0) {
            int mask = 0;
            for (int i = 0; i < frameData.length && i < 31; i++) {
                byte[] fd = frameData[i];
                boolean zero = true;
                for (int j = 0; j < fd.length; j++)
                    if (fd[j] != 0) {
                        zero = false;
                        break;
                    }
                if (zero) {
                    Arrays.fill(target.getImageData(i), (byte) 0);
                    mask |= 1 << i;
                }
            }
            opt$zeroMask = mask;
        }
        return bytes;
    }

    @Inject(method = "transferFrame", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$copy(int frame, CallbackInfo ci) {
        opt$dirty = true;
        var self = (DynamicTextureCustom) (Object) this;
        int size = opt$stride(self, frame, frame);
        if (size == 0) return;
        int zeros = opt$zeroMask;
        for (int i = 0; i < frameData.length; i++) {
            if (i < 31 && (zeros & (1 << i)) != 0) continue;
            System.arraycopy(frameData[i], frame * size, self.getImageData(i), 0, size);
        }
        if (opt$auditFrames && ++opt$copies == 64) System.out.println("AUDIT animation copies=64");
        ci.cancel();
    }

    @Inject(method = "transferBlendedFrame", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$blend(int first, int second, float factor, CallbackInfo ci) {
        opt$dirty = true;
        if (!(factor > 0 && factor < 1)) return;
        var self = (DynamicTextureCustom) (Object) this;
        int size = opt$stride(self, first, second);
        if (size == 0) return;
        int zeros = opt$zeroMask;
        float inv = 1.0f - factor;
        for (int i = 0; i < frameData.length; i++) {
            if (i < 31 && (zeros & (1 << i)) != 0) continue;
            byte[] from = frameData[i], to = self.getImageData(i);
            int a = first * size, b = second * size;
            for (int j = 0; j < size; j++)
                to[j] = (byte) (int) ((from[a + j] & 0xff) * inv + (from[b + j] & 0xff) * factor);
        }
        if (opt$auditFrames && ++opt$blends == 64) System.out.println("AUDIT animation blends=64");
        ci.cancel();
    }
}
