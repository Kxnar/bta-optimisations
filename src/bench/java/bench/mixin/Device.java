package bench.mixin;

import com.github.zarzelcow.legacylwjgl3.implementation.input.CombinedInputImplementation;
import java.nio.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The keyboard and mouse of {@link bench.Play} instead of the window's. */
@Mixin(value = CombinedInputImplementation.class, remap = false)
abstract class Device {
    @Inject(method = "pollKeyboard", at = @At("HEAD"), cancellable = true)
    private void keys(ByteBuffer to, CallbackInfo ci) {
        bench.Play.pollKeyboard(to);
        ci.cancel();
    }

    @Inject(method = "readKeyboard", at = @At("HEAD"), cancellable = true)
    private void typed(ByteBuffer to, CallbackInfo ci) {
        bench.Play.readKeyboard(to);
        ci.cancel();
    }

    @Inject(method = "pollMouse", at = @At("HEAD"), cancellable = true)
    private void buttons(IntBuffer at, ByteBuffer to, CallbackInfo ci) {
        bench.Play.pollMouse(at, to);
        ci.cancel();
    }

    @Inject(method = "readMouse", at = @At("HEAD"), cancellable = true)
    private void clicked(ByteBuffer to, CallbackInfo ci) {
        bench.Play.readMouse(to);
        ci.cancel();
    }
}
