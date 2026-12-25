package btaoptimisations.mixin.vulkan;

import btaoptimisations.vulkan.GammaCurve;
import btaoptimisations.vulkan.TerrainRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import net.minecraft.core.util.helper.MathHelper;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Draws the terrain with {@link TerrainRenderer}. What BTA does around it stays: sorting and the depth of water. */
@Mixin(value = TerrainRendererMultiDraw.class, remap = false)
abstract class TerrainMixin {
    @Shadow
    @Final
    private int[] drawCalls;

    @Shadow
    @Final
    private Vector3d renderPos, prevSort;

    @Shadow
    private boolean forceResort;

    /** BTA would reserve 128 MB for a buffer of vertices that stays empty now. */
    @ModifyConstant(method = "<init>", constant = @Constant(longValue = 0x8000000L), allow = 1)
    private long opt$reserveLittle(long size) {
        return 1 << 16;
    }

    @Inject(method = "renderSolidTerrain", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$drawSolid(float partialTick, CallbackInfo ci) {
        Minecraft minecraft = Minecraft.getMinecraft();
        minecraft.activeCamera.getPosition(partialTick, renderPos);
        // As BTA does, after every 8 blocks.
        if (forceResort || renderPos.distanceSquared(prevSort) > 64.0) {
            forceResort = false;
            prevSort.set(renderPos);
            minecraft.renderGlobal.resortChunks(
                    MathHelper.floor(renderPos.x), MathHelper.floor(renderPos.y), MathHelper.floor(renderPos.z));
        }
        drawCalls[1] = 0;
        drawCalls[0] = TerrainRenderer.solid(minecraft.currentWorld, renderPos);
        ci.cancel();
    }

    @Inject(method = "renderTranslucentTerrain", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$drawTranslucent(float partialTick, CallbackInfo ci) {
        // With this option, water is drawn into the depth buffer first. Then only the nearest of its faces show, while
        // without it they blend with those behind them.
        boolean depthFirst = GameSettings.TRANSPARENCY_DEPTH_CHECK.value;
        GammaCurve.setFacesApart(depthFirst);
        if (depthFirst) {
            GLRenderer.setColorMask(false, false, false, false);
            drawCalls[1] += TerrainRenderer.water(renderPos);
            GLRenderer.setColorMask(true, true, true, true);
        }
        boolean isNothingToDraw = depthFirst && drawCalls[1] == 0;
        if (!isNothingToDraw) drawCalls[1] += TerrainRenderer.water(renderPos);
        GammaCurve.setFacesApart(false);
        ci.cancel();
    }
}
