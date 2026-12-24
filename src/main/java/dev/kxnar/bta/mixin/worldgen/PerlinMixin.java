package dev.kxnar.bta.mixin.worldgen;

import dev.kxnar.bta.worldgen.PerlinNoise;
import net.minecraft.core.world.noise.ImprovedPerlinNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ImprovedPerlinNoise.class, remap = false)
abstract class PerlinMixin {
    @Shadow
    @Final
    private ImprovedPerlinNoise.LegacyNoiseType legacyNoiseType;

    @Shadow
    @Final
    private int[] p;

    @Shadow
    @Final
    public double xo;

    @Shadow
    @Final
    public double yo;

    @Shadow
    @Final
    public double zo;

    @Inject(method = "addRegion([DDDDIIIDDDD)[D", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$addRegion(
            double[] out,
            double x,
            double y,
            double z,
            int xSize,
            int ySize,
            int zSize,
            double xScale,
            double yScale,
            double zScale,
            double amplitude,
            CallbackInfoReturnable<double[]> cir) {
        if (((Object) this).getClass() != ImprovedPerlinNoise.class) return;
        cir.setReturnValue(PerlinNoise.addRegion(
                p,
                xo,
                yo,
                zo,
                legacyNoiseType.handleEdgeCaseY,
                legacyNoiseType.handleEdgeCaseZ,
                legacyNoiseType.doFarLands,
                out,
                x,
                y,
                z,
                xSize,
                ySize,
                zSize,
                xScale,
                yScale,
                zScale,
                amplitude));
    }
}
