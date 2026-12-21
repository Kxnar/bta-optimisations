package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ViewState;
import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.camera.*;
import net.minecraft.client.render.culling.CameraFrustum;
import org.joml.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=CameraFrustum.class, remap=false)
abstract class FrustumMixin implements ViewState.Source {
    @Shadow @Final private ICamera camera;
    @Shadow @Final private static Matrix4f matrix4f;
    @Shadow @Final private static FrustumIntersection frustum;
    @Unique private static boolean opt$calculated, opt$escaped;

    @Inject(method="recalcFrustrum", at=@At("RETURN"), allow=1)
    private static void opt$planes(CallbackInfo ci) {
        opt$calculated = GameSettings.FRUSTUM_CULLING.value;
    }

    // The public static accessor exposes mutable planes. An external owner could
    // subsequently change them independently of the projection matrix.
    @Inject(method="getFrustum", at=@At("HEAD"), allow=1)
    private static void opt$exposed(CallbackInfoReturnable<FrustumIntersection> cir) {
        opt$escaped = true;
    }

    public boolean btaopt$match(ViewState previous, float partial) {
        if (!opt$calculated || opt$escaped || !GameSettings.FRUSTUM_CULLING.value
                || camera.getClass() != EntityCameraFirstPerson.class
                || ((EntityCameraFirstPerson)camera).mob.getClass() != PlayerLocal.class
                || !(camera instanceof ViewState.Ready ready) || !ready.btaopt$ready()) {
            previous.invalidate();
            return false;
        }
        double x=camera.getX(partial),y=camera.getY(partial),z=camera.getZ(partial);
        previous.bind(frustum,x,y,z);
        return previous.match(matrix4f,x,y,z);
    }
}
