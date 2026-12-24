package fixture.mixin;

import fixture.MeshTrial;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "dev.kxnar.bta.mesh.PackedUpload", remap = false)
abstract class TransferWitness {
    @Inject(method = "stage", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void bypass(CallbackInfoReturnable<Boolean> cir) {
        if (MeshTrial.TRANSFER && MeshTrial.active && !MeshTrial.compact) cir.setReturnValue(false);
    }

    @Inject(method = "issue", at = @At("RETURN"))
    private static void count(CallbackInfoReturnable<Boolean> cir) {
        if (MeshTrial.TRANSFER && MeshTrial.active && cir.getReturnValueZ()) MeshTrial.decisions++;
    }
}
