package dev.kxnar.bta.mixin.vulkan;

import dev.kxnar.bta.vulkan.GammaCurve;
import dev.kxnar.bta.vulkan.TerrainRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import net.minecraft.core.util.helper.MathHelper;
import org.joml.Math;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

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

    // BTA's own terrain buffer stays empty.
    @ModifyConstant(method = "<init>", constant = @Constant(longValue = 0x8000000L), allow = 1)
    private long opt$small(long size) {
        return 1 << 16;
    }

    @Inject(method = "renderSolidTerrain", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$opaque(float t, CallbackInfo ci) {
        Minecraft minecraft = Minecraft.getMinecraft();
        minecraft.activeCamera.getPosition(t, renderPos);
        double x = renderPos.x - prevSort.x, y = renderPos.y - prevSort.y, z = renderPos.z - prevSort.z;
        if (forceResort || Math.fma(x, x, Math.fma(y, y, z * z)) > 64.0) {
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
    private void opt$translucent(float t, CallbackInfo ci) {
        boolean depth = GameSettings.TRANSPARENCY_DEPTH_CHECK.value;
        if (depth) GLRenderer.setColorMask(false, false, false, false);
        // Without that depth, faces of water blend with those behind them.
        GammaCurve.apart(depth);
        drawCalls[1] += TerrainRenderer.water(renderPos);
        if (depth) {
            GLRenderer.setColorMask(true, true, true, true);
            if (drawCalls[1] > 0) drawCalls[1] += TerrainRenderer.water(renderPos);
        }
        GammaCurve.apart(false);
        ci.cancel();
    }
}
