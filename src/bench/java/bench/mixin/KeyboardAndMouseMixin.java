package bench.mixin;

import bench.Play;
import com.github.zarzelcow.legacylwjgl3.implementation.input.CombinedInputImplementation;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The keyboard and mouse of {@link bench.Play} instead of the window's. */
@Mixin(value = CombinedInputImplementation.class, remap = false)
abstract class KeyboardAndMouseMixin {
    @Inject(method = "pollKeyboard", at = @At("HEAD"), cancellable = true)
    private void bench$pressedKeys(ByteBuffer to, CallbackInfo ci) {
        Play.pollKeyboard(to);
        ci.cancel();
    }

    @Inject(method = "readKeyboard", at = @At("HEAD"), cancellable = true)
    private void bench$keyEvents(ByteBuffer to, CallbackInfo ci) {
        Play.readKeyboard(to);
        ci.cancel();
    }

    @Inject(method = "pollMouse", at = @At("HEAD"), cancellable = true)
    private void bench$pressedButtons(IntBuffer at, ByteBuffer to, CallbackInfo ci) {
        Play.pollMouse(at, to);
        ci.cancel();
    }

    @Inject(method = "readMouse", at = @At("HEAD"), cancellable = true)
    private void bench$mouseEvents(ByteBuffer to, CallbackInfo ci) {
        Play.readMouse(to);
        ci.cancel();
    }
}
