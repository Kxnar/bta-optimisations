package dev.kxnar.bta.mixin;

import dev.kxnar.bta.BaseTerrain;
import net.minecraft.core.world.World;
import net.minecraft.core.world.type.WorldType;
import dev.kxnar.bta.NoisePair;
import dev.kxnar.bta.NoiseWindow;
import net.minecraft.core.world.generate.chunk.perlin.overworld.DensityGeneratorOverworld;
import net.minecraft.core.world.noise.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=DensityGeneratorOverworld.class, remap=false)
abstract class DensityMixin implements BaseTerrain.Isolated {
    @Redirect(method="generateDensityMap", at=@At(value="INVOKE", target=
            "Lnet/minecraft/core/world/World;getWorldType()Lnet/minecraft/core/world/type/WorldType;"), require=4, allow=4)
    private WorldType opt$type(World world) {
        return BaseTerrain.type(world);
    }

    @Shadow @Final private Noise3D maxLimitNoise;
    @Unique private boolean opt$pair;

    @Inject(method="generateDensityMap", at=@At("RETURN"), allow=1)
    private void opt$forecast(CallbackInfoReturnable<double[]> cir) {
        if (opt$pair && NoiseWindow.ENABLED && Thread.currentThread() instanceof NoiseWindow.Demand demand)
            demand.btaopt$forecast();
    }

    // Only this constructor creates both independent, fully owned ImprovedPerlin octave banks.
    @Inject(method="<init>(Lnet/minecraft/core/world/World;)V", at=@At("RETURN"), allow=1)
    private void opt$vanilla(CallbackInfo ci) {
        opt$pair = ((Object)this).getClass() == DensityGeneratorOverworld.class
                && Runtime.getRuntime().availableProcessors() >= 4;
    }

    @Redirect(method="generateDensityMap", at=@At(value="INVOKE", ordinal=1, target=
        "Lnet/minecraft/core/world/noise/Noise3D;getRegion([DDDDIIIDDD)[D"), allow=1)
    private double[] opt$lower(Noise3D noise, double[] out, double x, double y, double z,
                                int w, int h, int d, double sx, double sy, double sz) {
        if (opt$pair) return NoisePair.prepare(noise, maxLimitNoise, x, y, z, w, h, d, sx, sy, sz);
        return noise.getRegion(out, x, y, z, w, h, d, sx, sy, sz);
    }

    @Redirect(method="generateDensityMap", at=@At(value="INVOKE", ordinal=2, target=
        "Lnet/minecraft/core/world/noise/Noise3D;getRegion([DDDDIIIDDD)[D"), allow=1)
    private double[] opt$upper(Noise3D noise, double[] out, double x, double y, double z,
                                int w, int h, int d, double sx, double sy, double sz) {
        if (opt$pair) return NoisePair.consume(noise, out, x, y, z, w, h, d, sx, sy, sz);
        return noise.getRegion(out, x, y, z, w, h, d, sx, sy, sz);
    }
}
