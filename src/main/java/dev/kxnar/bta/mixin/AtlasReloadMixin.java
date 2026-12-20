package dev.kxnar.bta.mixin;

import dev.kxnar.bta.AtlasPixels;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.render.TextureManager;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=TextureManager.class, remap=false)
abstract class AtlasReloadMixin {
    @Unique private AtlasPixels opt$cache;

    @Inject(method="refreshTextures", at=@At("HEAD"), allow=1)
    private void opt$start(List<Throwable> errors, CallbackInfo ci) {
        opt$cache = AtlasPixels.supported() ? new AtlasPixels(FabricLoader.getInstance().getGameDir()) : null;
    }

    @Redirect(method="refreshTextures", at=@At(value="INVOKE", target=
            "Lnet/minecraft/client/render/texture/stitcher/AtlasStitcher;preinit()V"), allow=1)
    private void opt$dimensions(AtlasStitcher atlas) {
        if (opt$cache == null || atlas.getClass() != AtlasStitcher.class) atlas.preinit();
        else opt$cache.during(atlas::preinit);
    }

    @Redirect(method="refreshTextures", at=@At(value="INVOKE", target=
            "Lnet/minecraft/client/render/texture/stitcher/AtlasStitcher;init()V"), allow=1)
    private void opt$stitch(AtlasStitcher atlas) {
        if (opt$cache == null || atlas.getClass() != AtlasStitcher.class) atlas.init();
        else opt$cache.during(atlas::init);
    }

    @Inject(method="refreshTextures", at=@At("RETURN"), allow=1)
    private void opt$publish(List<Throwable> errors, CallbackInfo ci) {
        var cache = opt$cache;
        opt$cache = null;
        if (cache != null) cache.finish(errors != null && errors.isEmpty());
    }
}
