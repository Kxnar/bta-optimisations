package bench.mixin;

import net.minecraft.client.util.helper.FileOpener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A private benchmark desktop still shares the user's clipboard. Keep screenshots on disk. */
@Mixin(value = FileOpener.class, remap = false)
abstract class NoClipboardMixin {
    @Inject(method = "toClipboard", at = @At("HEAD"), cancellable = true)
    private static void bench$noClipboard(String path, CallbackInfoReturnable<Boolean> ci) {
        ci.setReturnValue(false);
    }
}
