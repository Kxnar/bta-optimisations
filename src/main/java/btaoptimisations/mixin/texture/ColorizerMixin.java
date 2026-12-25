package btaoptimisations.mixin.texture;

import btaoptimisations.texture.ColormapCache;
import btaoptimisations.texture.PngDecoder;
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
        private void opt$blend(ColorMap first, ColorMap second, float secondShare, CallbackInfo ci) {
            if (!(secondShare >= 0 && secondShare <= 1)) return;
            int[] from = first.buffer, to = second.buffer, result = currentColor.buffer;
            float firstShare = 1 - secondShare;
            for (int i = 0; i < result.length; i++) {
                int fromColour = from[i], toColour = to[i];
                // Colours are 0xRRGGBB, so red is in the bits from 16 on, green from 8 on.
                int red = (int) ((fromColour >> 16 & 0xFF) * firstShare + (toColour >> 16 & 0xFF) * secondShare);
                int green = (int) ((fromColour >> 8 & 0xFF) * firstShare + (toColour >> 8 & 0xFF) * secondShare);
                int blue = (int) ((fromColour & 0xFF) * firstShare + (toColour & 0xFF) * secondShare);
                result[i] = red << 16 | green << 8 | blue;
            }
            ci.cancel();
        }
    }
}
