package fixture.mixin;

import fixture.DrainTrace;
import net.minecraft.client.render.RenderGlobal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = RenderGlobal.class, remap = false)
abstract class DrainWitness {
    @Inject(
            method = "setDirty",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/terrain/ChunkRenderer;setDirty(Z)V"),
            allow = 1)
    private void reason(CallbackInfo ci) {
        DrainTrace.mark();
    }
}
