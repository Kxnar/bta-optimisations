package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.startup.StartupCacheLoader;
import dev.kxnar.bta.texture.AtlasPixelCache;
import java.util.Collection;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.render.TextureManager;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = TextureManager.class, remap = false)
abstract class AtlasReloadMixin {
    @Unique
    private AtlasPixelCache opt$cache;

    @Inject(method = "refreshTextures", at = @At("HEAD"), allow = 1)
    private void opt$start(List<Throwable> errors, CallbackInfo ci) {
        if (!AtlasPixelCache.supported()) {
            opt$cache = null;
            return;
        }
        AtlasPixelCache preloaded = StartupCacheLoader.takeAtlas();
        opt$cache = preloaded != null
                ? preloaded
                : new AtlasPixelCache(FabricLoader.getInstance().getGameDir());
    }

    @Redirect(
            method = "refreshTextures",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/render/texture/stitcher/AtlasStitcher;preinit()V"),
            allow = 1)
    private void opt$dimensions(AtlasStitcher atlas) {
        if (opt$cache == null || atlas.getClass() != AtlasStitcher.class) atlas.preinit();
        else opt$cache.during(atlas::preinit);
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
        if (opt$cache == null) manager.initDynamicTextures(errors);
        else opt$cache.during(() -> manager.initDynamicTextures(errors));
    }

    @Redirect(
            method = "refreshTextures",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/texture/stitcher/AtlasStitcher;init()V"),
            allow = 1)
    private void opt$stitch(AtlasStitcher atlas) {
        if (opt$cache == null || atlas.getClass() != AtlasStitcher.class) atlas.init();
        else opt$cache.during(atlas::init);
    }

    @Inject(method = "refreshTextures", at = @At("RETURN"), allow = 1)
    private void opt$publish(List<Throwable> errors, CallbackInfo ci) {
        var cache = opt$cache;
        opt$cache = null;
        if (cache != null) cache.finishAsync(errors != null && errors.isEmpty());
    }
}
