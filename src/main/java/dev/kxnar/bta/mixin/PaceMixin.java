package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Animations;
import dev.kxnar.bta.site.Crew;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.TextureManager;
import net.minecraft.core.Timer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Runs in every frame of a world, after the ticks and before anything is drawn. */
@Mixin(value=Minecraft.class,remap=false)
abstract class PaceMixin {
    @Shadow public TextureManager textureManager;
    @Shadow public volatile boolean isGamePaused;
    @Shadow @Final public Timer timer;

    @Inject(method="run",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/world/WorldClient;updatingLighting()Z"),allow=1)
    private void opt$pace(CallbackInfo ci) {
        if (textureManager instanceof Animations.Sliced some) some.btaopt$slice(timer.partialTicks);
        if (!isGamePaused) Crew.frame();
    }
}
