package fixture.mixin;

import fixture.LegacyClock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Only the pinned LegacyUI fixture sees the controlled sample time. */
@Pseudo
@Mixin(targets = "useless.legacyui.gui.screens.UtilGui", remap = false)
abstract class LegacyClockWitness {
    @Redirect(
            method = "getHotbarAlpha",
            at = @At(value = "INVOKE", target = "Ljava/lang/System;currentTimeMillis()J"),
            require = 2,
            allow = 2)
    private static long atSample() {
        return LegacyClock.active ? LegacyClock.now : System.currentTimeMillis();
    }
}
