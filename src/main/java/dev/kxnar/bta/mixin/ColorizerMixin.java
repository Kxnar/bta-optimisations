package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ColorCache;
import net.minecraft.client.render.colorizer.*;
import net.minecraft.client.render.texturepack.TexturePack;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

abstract class ColorizerMixin {
    @Mixin(value=Colorizers.class, remap=false)
    static abstract class Table {
        @Inject(method="loadColorData", at=@At("HEAD"), cancellable=true, allow=1)
        private static void opt$load(TexturePack texturePack, String path, CallbackInfoReturnable<ColorMap> cir) {
            if (texturePack!=null && texturePack.getClass()==net.minecraft.client.render.texturepack.TexturePackDefault.class
                    && path!=null && dev.kxnar.bta.AtlasPixels.supported())
                cir.setReturnValue(ColorCache.load(texturePack,path));
        }
    }

    @Mixin(value=Colorizer.class, remap=false)
    static abstract class Single {
        @Shadow @Final private ColorMap currentColor;
        @Inject(method="update(Lnet/minecraft/client/render/colorizer/ColorMap;Lnet/minecraft/client/render/colorizer/ColorMap;F)V",
                at=@At("HEAD"), cancellable=true, allow=1)
        private void opt$blendFast(ColorMap map1, ColorMap map2, float blend, CallbackInfo ci) {
            if (((Object)this).getClass() != Colorizer.class || !(blend >= 0.0f && blend <= 1.0f)) return;
            int[] dst = currentColor.buffer, a = map1.buffer, b = map2.buffer;
            if (dst.length != a.length || dst.length != b.length) return;
            float blend1 = 1.0f - blend;
            for (int i = 0; i < dst.length; i++) {
                int c1 = a[i], c2 = b[i];
                int r = (int)(((c1 >> 16) & 0xFF) * blend1 + ((c2 >> 16) & 0xFF) * blend);
                int g = (int)(((c1 >> 8) & 0xFF) * blend1 + ((c2 >> 8) & 0xFF) * blend);
                int bl = (int)((c1 & 0xFF) * blend1 + (c2 & 0xFF) * blend);
                dst[i] = (r << 16) | (g << 8) | bl;
            }
            ci.cancel();
        }
    }
}
