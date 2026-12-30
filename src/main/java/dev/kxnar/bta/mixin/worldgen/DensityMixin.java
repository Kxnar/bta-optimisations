package dev.kxnar.bta.mixin.worldgen;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.worldgen.PerlinNoise;
import dev.kxnar.bta.worldgen.WorkerWorld;
import java.util.Arrays;
import net.minecraft.core.world.World;
import net.minecraft.core.world.generate.chunk.perlin.overworld.DensityGeneratorOverworld;
import net.minecraft.core.world.noise.FractalNoise3D;
import net.minecraft.core.world.noise.Noise3D;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * How dense the ground is lies between two noises, each a sum of 16, and a third says how near to each. At most
 * points it is all one or the other, so the noise that does not matter there is left out.
 */
@Mixin(value = DensityGeneratorOverworld.class, remap = false)
abstract class DensityMixin {
    @Shadow
    @Final
    private World world;

    /** Main, low and high are all read together. Only a worker has a generator to itself. */
    @Unique
    private final double[][] opt$grids = new double[3][];

    @Redirect(
            method = "generateDensityMap",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/noise/Noise3D;getRegion([DDDDIIIDDD)[D"),
            require = 3,
            allow = 3)
    private double[] opt$layer(
            Noise3D noise,
            double[] grid,
            double x,
            double y,
            double z,
            int width,
            int height,
            int depth,
            double scaleX,
            double scaleY,
            double scaleZ,
            @Share("layer") LocalIntRef next) {
        int layer = next.get();
        next.set(layer + 1);
        boolean reuse = world instanceof WorkerWorld && noise.getClass() == FractalNoise3D.class && grid == null;
        // getRegion clears the supplied array before adding its octaves.
        if (reuse && opt$grids[layer] != null && opt$grids[layer].length == width * height * depth)
            grid = opt$grids[layer];
        if (layer != 0) PerlinNoise.skipUnneeded(layer == 2);
        try {
            var result = noise.getRegion(grid, x, y, z, width, height, depth, scaleX, scaleY, scaleZ);
            if (Audit.ON && reuse && grid != null) {
                var fresh = noise.getRegion(null, x, y, z, width, height, depth, scaleX, scaleY, scaleZ);
                Audit.check("reused noise grids", Arrays.equals(result, fresh));
            }
            if (reuse) opt$grids[layer] = result;
            if (layer == 0) PerlinNoise.noteUnneeded(result);
            return result;
        } finally {
            if (layer != 0) PerlinNoise.skipNothing();
        }
    }
}
