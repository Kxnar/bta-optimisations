package btaoptimisations.mixin.worldgen;

import btaoptimisations.worldgen.PerlinNoise;
import net.minecraft.core.world.noise.ImprovedPerlinNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** All noise that the terrain and the climate are made of, see {@link PerlinNoise}. */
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

    /** Null for a subclass, which may do something else. */
    @Unique
    private PerlinNoise opt$noise;

    @Inject(
            method = "<init>(Ljava/util/Random;Lnet/minecraft/core/world/noise/ImprovedPerlinNoise$LegacyNoiseType;)V",
            at = @At("RETURN"),
            allow = 1)
    private void opt$create(CallbackInfo ci) {
        if (((Object) this).getClass() == ImprovedPerlinNoise.class)
            opt$noise = new PerlinNoise(p, xo, yo, zo, legacyNoiseType);
    }

    @Inject(method = "addRegion([DDDDIIIDDDD)[D", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$addRegion(
            double[] out,
            double x,
            double y,
            double z,
            int sizeX,
            int sizeY,
            int sizeZ,
            double scaleX,
            double scaleY,
            double scaleZ,
            double amplitude,
            CallbackInfoReturnable<double[]> cir) {
        if (opt$noise != null)
            cir.setReturnValue(
                    opt$noise.addRegion(out, x, y, z, sizeX, sizeY, sizeZ, scaleX, scaleY, scaleZ, amplitude));
    }
}
