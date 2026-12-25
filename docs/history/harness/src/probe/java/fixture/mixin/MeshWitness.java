package fixture.mixin;

import fixture.MeshTrial;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "dev.kxnar.bta.mesh.SectionJob", remap = false)
abstract class MeshWitness {
    @Inject(method = "prepare", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void skip(CallbackInfoReturnable<Object> cir) {
        if (MeshTrial.bypass) cir.setReturnValue(null);
    }

    @Inject(method = "compact", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private static void pack(CallbackInfoReturnable<Boolean> cir) {
        if (MeshTrial.PACKED && MeshTrial.active) {
            MeshTrial.decisions++;
            cir.setReturnValue(MeshTrial.compact);
        }
    }

    @Inject(method = "publish", at = @At("RETURN"), allow = 1)
    private void count(CallbackInfoReturnable<Boolean> cir) {
        MeshTrial.committed++;
    }
}
