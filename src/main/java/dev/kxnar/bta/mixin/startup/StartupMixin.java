package dev.kxnar.bta.mixin.startup;

import dev.kxnar.bta.startup.ClassPreloader;
import dev.kxnar.bta.startup.StartupCacheLoader;
import dev.kxnar.bta.startup.WarmUpWorld;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Starts pure read-only local disk cache preloads at the beginning of
 * Minecraft.startGame() and shuts down the preload executor on return.
 */
@Mixin(value = Minecraft.class, remap = false)
abstract class StartupMixin {
    @Inject(method = "startGame", at = @At("HEAD"), allow = 1)
    private void opt$startBegin(CallbackInfo ci) {
        StartupCacheLoader.begin(StartupCacheLoader.gameDirOrNull());
    }

    @Inject(method = "startGame", at = @At("RETURN"), allow = 1)
    private void opt$startEnd(CallbackInfo ci) {
        StartupCacheLoader.end();
        WarmUpWorld.begin();
        ClassPreloader.begin();
    }
}
