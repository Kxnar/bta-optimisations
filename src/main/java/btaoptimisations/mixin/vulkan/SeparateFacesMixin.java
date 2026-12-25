package btaoptimisations.mixin.vulkan;

import btaoptimisations.vulkan.GammaCurve;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.tessellator.RenderBuffer;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tells {@link GammaCurve} which of BTA's draws have faces that do not cover each other, so that it can blend them
 * in one go. Only matters with the option colours=fast.
 */
final class SeparateFacesMixin {
    private SeparateFacesMixin() {}

    /** Lines only meet at the corners. Of the clouds only the faces in front are drawn, as depth comes first. */
    @Mixin(value = RenderGlobal.class, remap = false)
    abstract static class Scene {
        @Inject(
                method = {"drawBlockBreaking", "drawSelectionBox", "drawTileSelectionBox", "renderCloudsFancy"},
                at = @At("HEAD"))
        private void opt$begin(CallbackInfo ci) {
            GammaCurve.setFacesApart(true);
        }

        @Inject(
                method = {"drawBlockBreaking", "drawSelectionBox", "drawTileSelectionBox", "renderCloudsFancy"},
                at = @At("RETURN"))
        private void opt$end(CallbackInfo ci) {
            GammaCurve.setFacesApart(false);
        }

        /** The glow around the sun at dawn is a fan of triangles. */
        @WrapOperation(
                method = "renderSky",
                at =
                        @At(
                                value = "INVOKE",
                                ordinal = 0,
                                target = "Lnet/minecraft/client/render/tessellator/TessellatorGeneral;draw()V"),
                allow = 1)
        private void opt$dawn(TessellatorGeneral fan, Operation<Void> draw) {
            GammaCurve.setFacesApart(true);
            draw.call(fan);
            GammaCurve.setFacesApart(false);
        }

        @WrapOperation(
                method = "renderSky",
                at =
                        @At(
                                value = "INVOKE",
                                ordinal = 1,
                                target =
                                        "Lnet/minecraft/client/render/renderer/GLRenderer;render(Lnet/minecraft/client/render/tessellator/RenderBuffer;)V"),
                allow = 1)
        private void opt$stars(RenderBuffer stars, Operation<Void> draw) {
            GammaCurve.setFacesApart(true);
            draw.call(stars);
            GammaCurve.setFacesApart(false);
        }
    }

    /** Nearly all of their pixels are either solid or empty. */
    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles {
        @Inject(
                method = {"renderParticles", "renderLitParticles"},
                at = @At("HEAD"))
        private void opt$begin(CallbackInfo ci) {
            GammaCurve.setFacesApart(true);
        }

        @Inject(
                method = {"renderParticles", "renderLitParticles"},
                at = @At("RETURN"))
        private void opt$end(CallbackInfo ci) {
            GammaCurve.setFacesApart(false);
        }
    }
}
