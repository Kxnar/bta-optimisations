package fixture.mixin;

import fixture.MeshTrial;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "dev.kxnar.bta.mesh.Section", remap = false)
abstract class SplitWitness {
    @Inject(method = "split", at = @At("HEAD"), cancellable = true, allow = 1)
    private void policy(CallbackInfoReturnable<Integer> cir) {
        if (MeshTrial.active && MeshTrial.ADAPTIVE) {
            MeshTrial.decisions++;
            if (!MeshTrial.compact) cir.setReturnValue(8);
        }
    }
}
