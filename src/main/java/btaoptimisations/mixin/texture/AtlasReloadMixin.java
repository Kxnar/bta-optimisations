package btaoptimisations.mixin.texture;

import btaoptimisations.texture.AtlasPixelCache;
import java.util.Collection;
import java.util.List;
import net.minecraft.client.render.TextureManager;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Uses an {@link AtlasPixelCache} while BTA loads all textures. */
@Mixin(value = TextureManager.class, remap = false)
abstract class AtlasReloadMixin {
    /** Only during a reload, and only if images can be cached. */
    @Unique
    private AtlasPixelCache opt$cache;

    @Inject(method = "refreshTextures", at = @At("HEAD"), allow = 1)
    private void opt$begin(List<Throwable> errors, CallbackInfo ci) {
        opt$cache = AtlasPixelCache.begin();
    }

    @Inject(method = "refreshTextures", at = @At("RETURN"), allow = 1)
    private void opt$finish(List<Throwable> errors, CallbackInfo ci) {
        if (opt$cache != null) opt$cache.finish(errors != null && errors.isEmpty());
        opt$cache = null;
    }

    @Unique
    private void opt$withCache(Runnable part) {
        if (opt$cache == null) part.run();
        else opt$cache.during(part);
    }

    @Redirect(
            method = "refreshTextures",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/render/texture/stitcher/AtlasStitcher;preinit()V"),
            allow = 1)
    private void opt$sizes(AtlasStitcher atlas) {
        opt$withCache(atlas::preinit);
    }

    @Redirect(
            method = "refreshTextures",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/TextureManager;initDynamicTextures(Ljava/util/Collection;)V"),
            allow = 1)
    private void opt$animations(TextureManager manager, Collection<? super Throwable> errors) {
        opt$withCache(() -> manager.initDynamicTextures(errors));
    }

    @Redirect(
            method = "refreshTextures",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/texture/stitcher/AtlasStitcher;init()V"),
            allow = 1)
    private void opt$stitch(AtlasStitcher atlas) {
        opt$withCache(atlas::init);
    }
}
