package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.texture.AtlasPixelCache;
import dev.kxnar.bta.texture.ColormapCache;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.colorizer.ColorMap;
import net.minecraft.client.render.colorizer.Colorizer;
import net.minecraft.client.render.colorizer.Colorizers;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.render.texturepack.TexturePackDefault;
import net.minecraft.core.world.Dimension;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

abstract class ColorizerMixin {
    @Mixin(value = Colorizers.class, remap = false)
    abstract static class Table {
        @Shadow
        public static Minecraft mc;

        @Shadow
        @Final
        private static List<Colorizer> allColorizers;

        @Shadow
        private static Dimension lastDimension;

        @Inject(method = "reload", at = @At("HEAD"), cancellable = true, allow = 1)
        private static void opt$reloadEmpty(CallbackInfo ci) {
            if (mc != null && mc.currentWorld == null && allColorizers.size() == 14) {
                lastDimension = null;
                for (int i = 0; i < allColorizers.size(); i++) {
                    if (allColorizers.get(i) instanceof ColormapCache.Resettable r) r.btaopt$clear();
                    else return;
                }
                ci.cancel();
            }
        }

        @Inject(method = "loadColorData", at = @At("HEAD"), cancellable = true, allow = 1)
        private static void opt$load(TexturePack texturePack, String path, CallbackInfoReturnable<ColorMap> cir) {
            if (texturePack != null
                    && texturePack.getClass() == TexturePackDefault.class
                    && path != null
                    && AtlasPixelCache.supported()) cir.setReturnValue(ColormapCache.load(texturePack, path));
        }
    }

    @Mixin(value = Colorizer.class, remap = false)
    abstract static class Single implements ColormapCache.Resettable {
        @Shadow
        @Final
        private ColorMap currentColor;

        @Shadow
        private ColorMap defaultColor;

        @Shadow
        private TexturePack texturePack;

        public void btaopt$clear() {
            this.texturePack = null;
            this.defaultColor = null;
            Arrays.fill(this.currentColor.buffer, 0);
        }

        @Inject(
                method =
                        "update(Lnet/minecraft/client/render/colorizer/ColorMap;Lnet/minecraft/client/render/colorizer/ColorMap;F)V",
                at = @At("HEAD"),
                cancellable = true,
                allow = 1)
        private void opt$blendFast(ColorMap map1, ColorMap map2, float blend, CallbackInfo ci) {
            if (((Object) this).getClass() != Colorizer.class || !(blend >= 0.0f && blend <= 1.0f)) return;
            int[] dst = currentColor.buffer, a = map1.buffer, b = map2.buffer;
            if (dst.length != a.length || dst.length != b.length) return;
            float blend1 = 1.0f - blend;
            for (int i = 0; i < dst.length; i++) {
                int c1 = a[i], c2 = b[i];
                int r = (int) (((c1 >> 16) & 0xFF) * blend1 + ((c2 >> 16) & 0xFF) * blend);
                int g = (int) (((c1 >> 8) & 0xFF) * blend1 + ((c2 >> 8) & 0xFF) * blend);
                int bl = (int) ((c1 & 0xFF) * blend1 + (c2 & 0xFF) * blend);
                dst[i] = (r << 16) | (g << 8) | bl;
            }
            ci.cancel();
        }
    }
}
