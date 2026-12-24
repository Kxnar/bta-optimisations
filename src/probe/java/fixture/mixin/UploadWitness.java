package fixture.mixin;

import fixture.UploadTrial;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.kxnar.bta.texture.TextureUploads", remap = false)
abstract class UploadWitness {
    @Shadow(remap = false)
    public static void reset() {
        throw new AssertionError();
    }

    @Inject(method = "submit", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void compare(
            int id,
            boolean lightmap,
            int target,
            int level,
            int x,
            int y,
            int w,
            int h,
            int format,
            int type,
            ByteBuffer pixels,
            CallbackInfo ci) {
        if (!UploadTrial.ENABLED) return;
        if (UploadTrial.calls++ == 0) reset();
        if (UploadTrial.bypass) {
            GL41.glTexSubImage2D(target, level, x, y, w, h, format, type, pixels);
            ci.cancel();
        }
    }
}
