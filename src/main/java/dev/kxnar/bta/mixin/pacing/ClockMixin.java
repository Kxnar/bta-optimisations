package dev.kxnar.bta.mixin.pacing;

import dev.kxnar.bta.pacing.TickSlicer;
import net.minecraft.core.Timer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * BTA counts whole milliseconds between two frames. At 400 frames per second those are two or
 * three, so what moves evenly is drawn moving half as far again in every other frame.
 */
@Mixin(value = Timer.class, remap = false)
abstract class ClockMixin {
    @ModifyVariable(method = "advanceTime", at = @At("STORE"), ordinal = 0, require = 1, allow = 1)
    private double opt$exact(double seconds) {
        return (TickSlicer.read = System.nanoTime()) / 1e9;
    }
}
