package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TextureUploads;
import java.nio.ByteBuffer;
import net.minecraft.client.render.TextureManager;
import net.minecraft.client.render.texture.Texture;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=TextureManager.class, remap=false)
abstract class AnimationMixin {
    @Unique private int opt$layer, opt$x, opt$y, opt$w, opt$h, opt$maxMip;
    @Unique private boolean opt$baseUnchanged;

    @Inject(method={"refreshTextures", "updateTextureData", "initDynamicTextures"},
            at=@At("HEAD"), require=3, allow=3)
    private void opt$reset(CallbackInfo ci) {
        TextureUploads.reset();
    }

    @Redirect(method="updateDynamicTexture", at=@At(value="INVOKE",
            target="Lnet/minecraft/client/render/texture/stitcher/AtlasStitcher;bind(Ljava/lang/String;)V"), allow=1)
    private void opt$bind(AtlasStitcher atlas, String layer) {
        atlas.bind(layer);
        Texture texture = atlas.layerTextureMap.get(layer);
        opt$layer = atlas.getClass() == AtlasStitcher.class && texture != null && texture.getClass() == Texture.class
                ? texture.id() : 0;
        opt$baseUnchanged = false;
        opt$maxMip = 0;
    }

    // Leave update(), frame clocks, bindings and all mip generation in the game.
    @Redirect(method="updateDynamicTexture", at=@At(value="INVOKE",
            target="Lorg/lwjgl/opengl/GL41;glTexSubImage2D(IIIIIIIILjava/nio/ByteBuffer;)V"), require=2, allow=2)
    private void opt$upload(int target, int level, int x, int y, int w, int h, int format, int type, ByteBuffer pixels) {
        TextureUploads.submit(opt$layer, false, target, level, x, y, w, h, format, type, pixels);
        if (level == 0) {
            opt$x = x; opt$y = y; opt$w = w; opt$h = h;
            opt$baseUnchanged = !TextureUploads.lastUploaded();
        } else if (level == opt$maxMip && opt$maxMip > 0) {
            TextureUploads.markMipsClean(opt$layer, opt$x, opt$y, opt$w, opt$h, opt$maxMip);
        }
    }

    @Redirect(method="updateDynamicTexture", at=@At(value="INVOKE",
            target="Lorg/lwjgl/opengl/GL41;glGetTexParameteri(II)I"), allow=1)
    private int opt$maxLevel(int target, int pname) {
        int max = TextureUploads.maxLevel(opt$layer, target, pname);
        opt$maxMip = max;
        if (opt$baseUnchanged && TextureUploads.mipsClean(opt$layer, opt$x, opt$y, opt$w, opt$h, max)) {
            return 0;
        }
        return max;
    }
}
