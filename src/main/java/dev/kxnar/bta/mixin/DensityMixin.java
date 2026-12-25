package dev.kxnar.bta.mixin;

import dev.kxnar.bta.PerlinFast;
import net.minecraft.core.world.generate.chunk.perlin.overworld.DensityGeneratorOverworld;
import net.minecraft.core.world.noise.Noise3D;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/**
 * The main noise chooses between two others, and most points only need one of
 * them. The sixteen octaves of the other are not sampled there.
 */
@Mixin(value = DensityGeneratorOverworld.class, remap = false)
abstract class DensityMixin {
    @Unique
    private static final String opt$region = "Lnet/minecraft/core/world/noise/Noise3D;getRegion([DDDDIIIDDD)[D";

    @Unique
    private static final ThreadLocal<double[][]> opt$scratch = ThreadLocal.withInitial(() -> new double[3][]);

    @Unique
    private static double[] opt$buf(int slot, double[] out, int size) {
        if (out != null) return out;
        double[][] all = opt$scratch.get();
        double[] b = all[slot];
        if (b == null || b.length < size) all[slot] = b = new double[size];
        return b;
    }

    @Redirect(method = "generateDensityMap", at = @At(value = "INVOKE", target = opt$region, ordinal = 0), allow = 1)
    private double[] opt$main(
            Noise3D noise,
            double[] out,
            double x,
            double y,
            double z,
            int xs,
            int ys,
            int zs,
            double sx,
            double sy,
            double sz) {
        out = noise.getRegion(opt$buf(0, out, xs * ys * zs), x, y, z, xs, ys, zs, sx, sy, sz);
        PerlinFast.choose(out);
        return out;
    }

    @Redirect(method = "generateDensityMap", at = @At(value = "INVOKE", target = opt$region, ordinal = 1), allow = 1)
    private double[] opt$low(
            Noise3D noise,
            double[] out,
            double x,
            double y,
            double z,
            int xs,
            int ys,
            int zs,
            double sx,
            double sy,
            double sz) {
        PerlinFast.only(false);
        try {
            return noise.getRegion(opt$buf(1, out, xs * ys * zs), x, y, z, xs, ys, zs, sx, sy, sz);
        } finally {
            PerlinFast.all();
        }
    }

    @Redirect(method = "generateDensityMap", at = @At(value = "INVOKE", target = opt$region, ordinal = 2), allow = 1)
    private double[] opt$high(
            Noise3D noise,
            double[] out,
            double x,
            double y,
            double z,
            int xs,
            int ys,
            int zs,
            double sx,
            double sy,
            double sz) {
        PerlinFast.only(true);
        try {
            return noise.getRegion(opt$buf(2, out, xs * ys * zs), x, y, z, xs, ys, zs, sx, sy, sz);
        } finally {
            PerlinFast.all();
        }
    }
}
