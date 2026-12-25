package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TextWidths;
import net.minecraft.client.render.font.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(
        value = {FontFile.class, FontMonospace.class},
        remap = false)
abstract class FontInitMixin {
    @Inject(
            method = "init",
            at = {@At("HEAD"), @At("RETURN")},
            require = 2)
    private void opt$changed(CallbackInfo ci) {
        TextWidths.invalidate();
    }
}
