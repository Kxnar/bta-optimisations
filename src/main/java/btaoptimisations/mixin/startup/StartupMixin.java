package btaoptimisations.mixin.startup;

import btaoptimisations.cache.CacheFile;
import btaoptimisations.startup.ClassPreloader;
import btaoptimisations.startup.WarmUpWorld;
import btaoptimisations.texture.AtlasPixelCache;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Work that can be done in the background while the game starts, and before the player opens a world. */
@Mixin(value = Minecraft.class, remap = false)
abstract class StartupMixin {
    @Inject(method = "startGame", at = @At("HEAD"), allow = 1)
    private void opt$startBegin(CallbackInfo ci) {
        CacheFile.removeOldFiles();
        AtlasPixelCache.preload();
    }

    @Inject(method = "startGame", at = @At("RETURN"), allow = 1)
    private void opt$startEnd(CallbackInfo ci) {
        WarmUpWorld.begin();
        ClassPreloader.begin();
    }
}
