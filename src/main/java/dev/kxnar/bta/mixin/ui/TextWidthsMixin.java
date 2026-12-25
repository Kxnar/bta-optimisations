package dev.kxnar.bta.mixin.ui;

import dev.kxnar.bta.ui.TextWidthCache;
import net.minecraft.client.render.font.Font;
import net.minecraft.client.render.font.FontRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = FontRenderer.class, remap = false)
abstract class TextWidthsMixin {
    @Unique
    private final TextWidthCache opt$widths = new TextWidthCache();

    // Font selection still runs on every call. Direct font API calls, wrapping
    // and rendering still go through the game, including all obfuscation draws.
    @Redirect(
            method = {
                "stringWidth(Lnet/minecraft/client/render/font/Font;Ljava/lang/CharSequence;)I",
                "stringWidthDouble(Ljava/lang/CharSequence;)D"
            },
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/font/FontRenderer;stringWidthDouble(Lnet/minecraft/client/render/font/Font;Ljava/lang/CharSequence;)D"),
            require = 2,
            allow = 2)
    private double opt$width(FontRenderer renderer, Font font, CharSequence text) {
        return opt$widths.measure(renderer, font, text);
    }
}
