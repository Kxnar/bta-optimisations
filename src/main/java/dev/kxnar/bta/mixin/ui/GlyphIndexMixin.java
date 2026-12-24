package dev.kxnar.bta.mixin.ui;

import java.util.Arrays;
import net.minecraft.client.render.font.FontFile;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = FontFile.class, remap = false)
abstract class GlyphIndexMixin {
    @Shadow
    @Final
    public static int[] CHARACTER_INDICES;

    // Fill in reverse to retain String.indexOf's first occurrence. The remaining
    // Java loop still applies the original blacklist to the same array.
    @Redirect(method = "<clinit>", at = @At(value = "INVOKE", target = "Ljava/lang/String;indexOf(I)I"), allow = 1)
    private static int opt$first(String chars, int code) {
        if (code == 0) {
            Arrays.fill(CHARACTER_INDICES, -1);
            for (int i = chars.length() - 1; i >= 0; i--) {
                char c = chars.charAt(i);
                if (c < CHARACTER_INDICES.length) CHARACTER_INDICES[c] = i;
            }
        }
        return CHARACTER_INDICES[code];
    }
}
