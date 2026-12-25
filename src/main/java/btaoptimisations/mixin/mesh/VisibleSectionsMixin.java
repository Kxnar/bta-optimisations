package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.MeshScheduler;
import btaoptimisations.mesh.VisibleSections;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.culling.CameraFrustum;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link VisibleSections} decides which sections are drawn. BTA does that before it has moved its grid and updated
 * the sections, we do it afterwards.
 */
@Mixin(value = RenderGlobal.class, remap = false)
abstract class VisibleSectionsMixin {
    @Inject(method = "cull", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$cull(CameraFrustum frustum, float partial, CallbackInfo ci) {
        ci.cancel();
    }

    @Mixin(value = TerrainRendererMultiDraw.class, remap = false)
    abstract static class Lists {
        @Shadow
        @Final
        private Vector3d renderPos;

        @Inject(
                method = "renderSolidTerrain",
                allow = 1,
                at =
                        @At(
                                value = "INVOKE",
                                ordinal = 0,
                                target =
                                        "Lnet/minecraft/client/render/tessellator/TessellatorTerrainImpl$TerrainVertexConfig;enable(II)V"))
        private void opt$view(float t, CallbackInfo ci) {
            VisibleSections.MAIN.updateForGame(
                    Minecraft.getMinecraft().currentWorld, renderPos.x, renderPos.y, renderPos.z);
            MeshScheduler.updateVisibility();
        }
    }
}
