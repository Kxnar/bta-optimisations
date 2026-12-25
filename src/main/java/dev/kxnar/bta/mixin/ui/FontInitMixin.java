package dev.kxnar.bta.mixin.ui;

import dev.kxnar.bta.ui.TextWidthCache;
import net.minecraft.client.render.font.FontFile;
import net.minecraft.client.render.font.FontMonospace;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Another font has other widths. */
@Mixin(
        value = {FontFile.class, FontMonospace.class},
        remap = false)
abstract class FontInitMixin {
    @Inject(
            method = "init",
            at = {@At("HEAD"), @At("RETURN")},
            require = 2)
    private void opt$changed(CallbackInfo ci) {
        TextWidthCache.invalidate();
    }
}
