package fixture.mixin;

import fixture.QuitTrial;
import net.minecraft.client.gui.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value={ScreenMainMenu.class,ScreenPause.class},remap=false)
abstract class MenuWitness {
    @Inject(method="render",at=@At("RETURN"))
    private void fixture$rendered(CallbackInfo ci) { QuitTrial.rendered(this); fixture.Lifecycle.menu(this); }
}
