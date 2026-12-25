package btaoptimisations.mixin.pacing;

import btaoptimisations.pacing.LateTickView;
import net.minecraft.core.Timer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * BTA counts whole milliseconds between two frames. At 400 frames per second those are two or
 * three, so what moves evenly is drawn moving half as far again in every other frame.
 */
@Mixin(value = Timer.class, remap = false)
abstract class FrameClockMixin {
    @ModifyVariable(method = "advanceTime", at = @At("STORE"), ordinal = 0, require = 1, allow = 1)
    private double opt$exact(double seconds) {
        return LateTickView.readClock() / 1e9;
    }
}
