package btaoptimisations.mixin.worldgen;

import btaoptimisations.worldgen.PerlinNoise;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.core.world.generate.chunk.perlin.overworld.DensityGeneratorOverworld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * How dense the ground is lies between two noises, each a sum of 16, and a third says how near to each. At most
 * points it is all one or the other, so the noise that does not matter there is left out.
 */
@Mixin(value = DensityGeneratorOverworld.class, remap = false)
abstract class DensityMixin {
    @Unique
    private static final String opt$NOISE = "Lnet/minecraft/core/world/noise/Noise3D;getRegion([DDDDIIIDDD)[D";

    @ModifyExpressionValue(
            method = "generateDensityMap",
            at = @At(value = "INVOKE", target = opt$NOISE, ordinal = 0),
            allow = 1)
    private double[] opt$afterMainNoise(double[] main) {
        PerlinNoise.noteUnneeded(main);
        return main;
    }

    @Inject(method = "generateDensityMap", at = @At(value = "INVOKE", target = opt$NOISE, ordinal = 1), allow = 1)
    private void opt$beforeLowNoise(CallbackInfoReturnable<double[]> cir) {
        PerlinNoise.skipUnneeded(false);
    }

    @Inject(method = "generateDensityMap", at = @At(value = "INVOKE", target = opt$NOISE, ordinal = 2), allow = 1)
    private void opt$beforeHighNoise(CallbackInfoReturnable<double[]> cir) {
        PerlinNoise.skipUnneeded(true);
    }

    @Inject(
            method = "generateDensityMap",
            at = @At(value = "INVOKE", target = opt$NOISE, ordinal = 2, shift = At.Shift.AFTER),
            allow = 1)
    private void opt$afterHighNoise(CallbackInfoReturnable<double[]> cir) {
        PerlinNoise.skipNothing();
    }
}
