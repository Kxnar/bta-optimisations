package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.texture.AnimationScheduler;
import dev.kxnar.bta.texture.TextureUploads;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.TextureManager;
import net.minecraft.client.render.dynamictexture.DynamicTexture;
import net.minecraft.client.render.texture.Texture;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import net.minecraft.client.util.helper.Buffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = TextureManager.class, remap = false)
abstract class AnimationMixin implements AnimationScheduler.Sliced {
    @Shadow
    public abstract void updateDynamicTextures(boolean isPaused);

    @Unique
    private static final boolean opt$uploadTrial = Boolean.getBoolean("fixture.uploadTrial");

    @Unique
    private final AnimationScheduler<DynamicTexture> opt$animations = new AnimationScheduler<>();

    @Unique
    private boolean opt$slicing, opt$paused;

    @Inject(method = "updateDynamicTextures", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$skipEmptySlice(boolean isPaused, CallbackInfo ci) {
        if (opt$slicing && !opt$animations.hasDue(Minecraft.getMinecraft().timer.partialTicks)) ci.cancel();
    }

    // Its loop, error handling and pause test stay in the game. Only the list is another one.
    @Redirect(
            method = "updateDynamicTextures",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;values()Ljava/util/Collection;"),
            allow = 1)
    private Collection<DynamicTexture> opt$some(Map<?, DynamicTexture> textures, boolean isPaused) {
        if (opt$slicing) return opt$animations.due(Minecraft.getMinecraft().timer.partialTicks);
        // Without a world there is no frame hook that would do the rest.
        if (Minecraft.getMinecraft().currentWorld == null) {
            opt$animations.clear();
            return textures.values();
        }
        opt$paused = isPaused;
        return opt$animations.tick(textures.values());
    }

    @Override
    public void btaopt$slice(float partialTicks) {
        if (!opt$animations.hasDue(partialTicks)) return;
        opt$slicing = true;
        try {
            updateDynamicTextures(opt$paused);
        } finally {
            opt$slicing = false;
        }
    }

    @Unique
    private int opt$layer, opt$x, opt$y, opt$w, opt$h, opt$maxMip;

    @Unique
    private boolean opt$baseUnchanged;

    @Unique
    private final IdentityHashMap<DynamicTexture, byte[][]> opt$lastPixels = new IdentityHashMap<>();

    @Inject(
            method = {"refreshTextures", "updateTextureData", "initDynamicTextures"},
            at = @At("HEAD"),
            require = 3,
            allow = 3)
    private void opt$reset(CallbackInfo ci) {
        TextureUploads.reset();
        opt$animations.clear();
        opt$lastPixels.clear();
    }

    /** Fast bit-exact dynamic texture upload: skips unchanged layers via Arrays.equals and avoids Math.pow/byte-by-byte mips. */
    @Inject(method = "updateDynamicTexture", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$fastDynamic(DynamicTexture dt, CallbackInfo ci) {
        var icon = dt.targetTexture;
        var atlas = icon.parentAtlas;
        if (atlas.getClass() != AtlasStitcher.class) return;
        byte[][] prev = opt$lastPixels.get(dt);
        boolean trackable = prev != null && dt instanceof AnimationScheduler.Trackable;
        if (trackable) ((AnimationScheduler.Trackable) dt).btaopt$clearDirty();
        dt.update();
        if (trackable && !((AnimationScheduler.Trackable) dt).btaopt$dirty()) {
            ci.cancel();
            return;
        }
        int layers = atlas.layerCount;
        if (prev == null || prev.length != layers) {
            prev = new byte[layers][];
            opt$lastPixels.put(dt, prev);
        }
        int width = icon.width, height = icon.height, ix = icon.iconX, iy = icon.iconY;
        boolean doMips = GameSettings.MIPMAP_LEVELS.value > 0 && atlas.hasMipmaps();
        for (int i = 0; i < layers; i++) {
            byte[] src = dt.getImageData(i);
            byte[] old = prev[i];
            if (old != null && old.length == src.length && Arrays.equals(src, old)) continue;
            if (old == null || old.length != src.length) prev[i] = src.clone();
            else System.arraycopy(src, 0, old, 0, src.length);
            String layerName = atlas.idToLayerMap.get(i);
            atlas.bind(layerName);
            Texture texture = atlas.layerTextureMap.get(layerName);
            int layerId = texture != null && texture.getClass() == Texture.class ? texture.id() : 0;
            Buffer.checkBufferSize(src.length);
            ByteBuffer buf = Buffer.buffer;
            buf.clear();
            buf.put(src);
            buf.flip();
            if (opt$uploadTrial) TextureUploads.submit(layerId, false, 3553, 0, ix, iy, width, height, 6408, 5121, buf);
            else TextureUploads.submitDirect(layerId, 3553, 0, ix, iy, width, height, 6408, 5121, buf);
            if (!doMips) continue;
            int maxLevel = TextureUploads.maxLevel(layerId, 3553, 33085);
            if (opt$uploadTrial
                    && !TextureUploads.lastUploaded()
                    && TextureUploads.mipsClean(layerId, ix, iy, width, height, maxLevel)) continue;
            for (int level = 1; level <= maxLevel; level++) {
                int step = 1 << level;
                int mw = width / step, mh = height / step;
                if (mw <= 0 || mh <= 0) break;
                buf.clear();
                for (int my = 0; my < mh; my++) {
                    int row = (my * step) * width;
                    for (int mx = 0; mx < mw; mx++) {
                        int si = (row + mx * step) << 2;
                        buf.put(src[si]).put(src[si + 1]).put(src[si + 2]).put(src[si + 3]);
                    }
                }
                buf.flip();
                if (opt$uploadTrial)
                    TextureUploads.submit(layerId, false, 3553, level, ix / step, iy / step, mw, mh, 6408, 5121, buf);
                else TextureUploads.submitDirect(layerId, 3553, level, ix / step, iy / step, mw, mh, 6408, 5121, buf);
            }
            if (opt$uploadTrial && maxLevel > 0) TextureUploads.markMipsClean(layerId, ix, iy, width, height, maxLevel);
        }
        ci.cancel();
    }

    @Redirect(
            method = "updateDynamicTexture",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/texture/stitcher/AtlasStitcher;bind(Ljava/lang/String;)V"),
            allow = 1)
    private void opt$bind(AtlasStitcher atlas, String layer) {
        atlas.bind(layer);
        Texture texture = atlas.layerTextureMap.get(layer);
        opt$layer = atlas.getClass() == AtlasStitcher.class && texture != null && texture.getClass() == Texture.class
                ? texture.id()
                : 0;
        opt$baseUnchanged = false;
        opt$maxMip = 0;
    }

    // Leave update(), frame clocks, bindings and all mip generation in the game.
    @Redirect(
            method = "updateDynamicTexture",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lorg/lwjgl/opengl/GL41;glTexSubImage2D(IIIIIIIILjava/nio/ByteBuffer;)V"),
            require = 2,
            allow = 2)
    private void opt$upload(
            int target, int level, int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
        TextureUploads.submit(opt$layer, false, target, level, x, y, width, height, format, type, pixels);
        if (level == 0) {
            opt$x = x;
            opt$y = y;
            opt$w = width;
            opt$h = height;
            opt$baseUnchanged = !TextureUploads.lastUploaded();
        } else if (level == opt$maxMip && opt$maxMip > 0) {
            TextureUploads.markMipsClean(opt$layer, opt$x, opt$y, opt$w, opt$h, opt$maxMip);
        }
    }

    @Redirect(
            method = "updateDynamicTexture",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL41;glGetTexParameteri(II)I"),
            allow = 1)
    private int opt$maxLevel(int target, int pname) {
        int max = TextureUploads.maxLevel(opt$layer, target, pname);
        opt$maxMip = max;
        if (opt$baseUnchanged && TextureUploads.mipsClean(opt$layer, opt$x, opt$y, opt$w, opt$h, max)) {
            return 0;
        }
        return max;
    }
}
