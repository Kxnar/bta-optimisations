package fixture.mixin;

import fixture.Lifecycle;
import fixture.QuitTrial;
import net.minecraft.client.gui.ScreenMainMenu;
import net.minecraft.client.gui.ScreenPause;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(
        value = {ScreenMainMenu.class, ScreenPause.class},
        remap = false)
abstract class MenuWitness {
    @Inject(method = "render", at = @At("HEAD"), allow = 1)
    private void fixture$rendering(CallbackInfo ci) {
        QuitTrial.rendering(this);
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void fixture$rendered(CallbackInfo ci) {
        QuitTrial.rendered(this);
        Lifecycle.menu(this);
    }
}
