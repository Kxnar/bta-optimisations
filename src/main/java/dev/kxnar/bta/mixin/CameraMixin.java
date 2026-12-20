package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ViewState;
import net.minecraft.client.render.camera.EntityCamera;
import org.spongepowered.asm.mixin.*;

@Mixin(value=EntityCamera.class, remap=false)
abstract class CameraMixin implements ViewState.Ready {
    @Shadow private double hhO;

    // The first call to getY can initialise hhO. Never advance that call.
    public boolean btaopt$ready() { return Double.isFinite(hhO); }
}
