package dev.kxnar.bta.mixin;

import dev.kxnar.bta.VisibilityGraph;
import net.minecraft.client.render.culling.CameraFrustum;
import org.joml.FrustumIntersection;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=CameraFrustum.class,remap=false)
abstract class VisibilityMixin {
    @Shadow @Final private static FrustumIntersection frustum;
    @Unique private static final VisibilityGraph opt$graph=new VisibilityGraph();
    @Unique private static final boolean opt$checkGraph=Boolean.getBoolean("btaopt.audit");
    @Unique private static boolean opt$external;
    @Unique private static int opt$culled;

    @Inject(method="recalcFrustrum",at=@At("RETURN"),allow=1)
    private static void opt$projection(CallbackInfo ci) { opt$graph.reset(); }

    @Inject(method="getFrustum",at=@At("HEAD"),allow=1)
    private static void opt$escape(CallbackInfoReturnable<FrustumIntersection> cir) { opt$external=true; }

    // All camera, entity bounds and distance callbacks have already run. The same
    // six rounded floats enter JOML on both paths. Never change the visible set.
    @Redirect(method="isVisible",at=@At(value="INVOKE",target=
            "Lorg/joml/FrustumIntersection;testAab(FFFFFF)Z"),allow=1)
    private boolean opt$parent(FrustumIntersection planes,float x,float y,float z,float xx,float yy,float zz) {
        if (!opt$external && planes==frustum && opt$graph.reject(planes,x,y,z,xx,yy,zz)) {
            if (opt$checkGraph) {
                if (planes.testAab(x,y,z,xx,yy,zz)) throw new AssertionError("visible graph leaf");
                if (++opt$culled==1000) System.out.println("AUDIT graph rejections=1000");
            }
            return false;
        }
        return planes.testAab(x,y,z,xx,yy,zz);
    }
}
