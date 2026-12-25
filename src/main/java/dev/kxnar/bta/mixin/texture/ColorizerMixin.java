package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.texture.ColormapCache;
import dev.kxnar.bta.texture.PngDecoder;
import net.minecraft.client.render.colorizer.ColorMap;
import net.minecraft.client.render.colorizer.Colorizer;
import net.minecraft.client.render.colorizer.Colorizers;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.render.texturepack.TexturePackDefault;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The colours of grass, leaves, water and sky, which change with the season. */
final class ColorizerMixin {
    private ColorizerMixin() {}

    @Mixin(value = Colorizers.class, remap = false)
    abstract static class Table {
        @Inject(method = "loadColorData", at = @At("HEAD"), cancellable = true, allow = 1)
        private static void opt$load(TexturePack pack, String path, CallbackInfoReturnable<ColorMap> cir) {
            if (pack != null && pack.getClass() == TexturePackDefault.class && PngDecoder.onlyJavaDecodes())
                cir.setReturnValue(ColormapCache.load(pack, path));
        }
    }

    @Mixin(value = Colorizer.class, remap = false)
    abstract static class Single {
        @Shadow
        @Final
        private ColorMap currentColor;

        /** The same as calling {@code Colorizer.blendColor} for each of the 65,536 colours, but in one simple loop. */
        @Inject(
                method =
                        "update(Lnet/minecraft/client/render/colorizer/ColorMap;Lnet/minecraft/client/render/colorizer/ColorMap;F)V",
                at = @At("HEAD"),
                cancellable = true,
                allow = 1)
        private void opt$blend(ColorMap first, ColorMap second, float share, CallbackInfo ci) {
            if (!(share >= 0 && share <= 1)) return;
            int[] from = first.buffer, to = second.buffer, result = currentColor.buffer;
            float rest = 1 - share;
            for (int i = 0; i < result.length; i++) {
                int a = from[i], b = to[i];
                int red = (int) ((a >> 16 & 0xFF) * rest + (b >> 16 & 0xFF) * share);
                int green = (int) ((a >> 8 & 0xFF) * rest + (b >> 8 & 0xFF) * share);
                int blue = (int) ((a & 0xFF) * rest + (b & 0xFF) * share);
                result[i] = red << 16 | green << 8 | blue;
            }
            ci.cancel();
        }
    }
}
