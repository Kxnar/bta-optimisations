package dev.kxnar.bta.mixin;

import dev.kxnar.bta.StartupParallel;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Starts pure read-only local disk cache preloads at the beginning of
 * Minecraft.startGame() and shuts down the preload executor on return.
 */
@Mixin(value = Minecraft.class, remap = false)
abstract class StartupMixin {
    @Inject(method = "startGame", at = @At("HEAD"), allow = 1)
    private void opt$startBegin(CallbackInfo ci) {
        StartupParallel.begin(StartupParallel.gameDirOrNull());
    }

    @Inject(method = "startGame", at = @At("RETURN"), allow = 1)
    private void opt$startEnd(CallbackInfo ci) {
        StartupParallel.end();
        dev.kxnar.bta.mesh.Rehearsal.begin();
        dev.kxnar.bta.Classes.begin();
    }
}
