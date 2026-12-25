package btaoptimisations.mixin.texture;

import btaoptimisations.texture.AnimationScheduler;
import btaoptimisations.texture.TextureUploads;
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

/**
 * Animated textures such as water and fire. BTA draws and uploads the next picture of all of them in every
 * tick. Here they are spread over the frames of the tick ({@link AnimationScheduler}), and a picture that
 * did not change is not uploaded.
 */
@Mixin(value = TextureManager.class, remap = false)
abstract class AnimatedTexturesMixin implements AnimationScheduler.Sliced {
    @Shadow
    public abstract void updateDynamicTextures(boolean isPaused);

    @Unique
    private final AnimationScheduler<DynamicTexture> opt$animations = new AnimationScheduler<>();

    @Unique
    private boolean opt$slicing, opt$paused;

    /** What was last uploaded of each texture, for each layer of the atlas. */
    @Unique
    private final IdentityHashMap<DynamicTexture, byte[][]> opt$uploaded = new IdentityHashMap<>();

    @Inject(
            method = {"refreshTextures", "updateTextureData", "initDynamicTextures"},
            at = @At("HEAD"),
            require = 3,
            allow = 3)
    private void opt$reset(CallbackInfo ci) {
        TextureUploads.reset();
        opt$animations.clear();
        opt$uploaded.clear();
    }

    // ---- When: between two ticks, part by part.

    /** In every frame, see FrameStartMixin. */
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

    /** BTA goes through all textures, and still handles pausing and errors. This tells it which ones. */
    @Redirect(
            method = "updateDynamicTextures",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;values()Ljava/util/Collection;"),
            allow = 1)
    private Collection<DynamicTexture> opt$choose(Map<?, DynamicTexture> textures, boolean isPaused) {
        if (opt$slicing) return opt$animations.takeDue(Minecraft.getMinecraft().timer.partialTicks);
        if (Minecraft.getMinecraft().currentWorld == null) {
            // Nothing calls btaopt$slice at the title screen.
            opt$animations.clear();
            return textures.values();
        }
        opt$paused = isPaused;
        return opt$animations.tick(textures.values());
    }

    // ---- What: only layers that have changed.

    @Inject(method = "updateDynamicTexture", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$update(DynamicTexture texture, CallbackInfo ci) {
        var atlas = texture.targetTexture.parentAtlas;
        if (atlas.getClass() != AtlasStitcher.class) return;
        ci.cancel();

        byte[][] uploaded = opt$uploaded.get(texture);
        var trackable = uploaded != null && texture instanceof AnimationScheduler.Trackable t ? t : null;
        if (trackable != null) trackable.btaopt$clearDirty();
        texture.update();
        if (trackable != null && !trackable.btaopt$dirty()) return;

        if (uploaded == null || uploaded.length != atlas.layerCount)
            opt$uploaded.put(texture, uploaded = new byte[atlas.layerCount][]);
        for (int layer = 0; layer < uploaded.length; layer++) {
            byte[] pixels = texture.getImageData(layer);
            if (Arrays.equals(pixels, uploaded[layer])) continue;
            if (uploaded[layer] == null || uploaded[layer].length != pixels.length) uploaded[layer] = pixels.clone();
            else System.arraycopy(pixels, 0, uploaded[layer], 0, pixels.length);
            opt$upload(atlas, atlas.idToLayerMap.get(layer), texture, pixels);
        }
    }

    @Unique
    private static void opt$upload(AtlasStitcher atlas, String layer, DynamicTexture animation, byte[] pixels) {
        var icon = animation.targetTexture;
        int x = icon.iconX, y = icon.iconY, width = icon.width, height = icon.height;
        atlas.bind(layer);
        Buffer.checkBufferSize(pixels.length);
        ByteBuffer buffer = Buffer.buffer;
        TextureUploads.upload(0, x, y, width, height, buffer.clear().put(pixels).flip());
        if (GameSettings.MIPMAP_LEVELS.value <= 0 || !atlas.hasMipmaps()) return;

        Texture texture = atlas.layerTextureMap.get(layer);
        boolean isPlainTexture = texture != null && texture.getClass() == Texture.class;
        int highest = TextureUploads.highestLevel(isPlainTexture ? texture.id() : 0);
        // As in BTA, a smaller picture has every second pixel of the one before.
        for (int level = 1; level <= highest; level++) {
            int step = 1 << level;
            int levelWidth = width / step, levelHeight = height / step;
            if (levelWidth == 0 || levelHeight == 0) break;
            buffer.clear();
            for (int row = 0; row < levelHeight; row++)
                for (int column = 0; column < levelWidth; column++)
                    buffer.put(pixels, (row * width + column) * step * 4, 4);
            TextureUploads.upload(level, x / step, y / step, levelWidth, levelHeight, buffer.flip());
        }
    }
}
