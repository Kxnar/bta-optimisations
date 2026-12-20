package fixture.mixin;

import fixture.Scenario;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="com.sajmonoriginal.betterwithbags.render.TileEntityRendererBackpack", remap=false)
abstract class BagRenderer {
    @Inject(method="doRender(Lnet/minecraft/client/render/tessellator/TessellatorGeneral;Lcom/sajmonoriginal/betterwithbags/block/TileEntityBackpack;DDDF)V", at=@At("RETURN"))
    private void rendered(CallbackInfo ci) {
        Scenario.rendered++;
    }
}
