package fixture.mixin;

import fixture.TerrainStages;
import net.minecraft.core.world.generate.chunk.perlin.overworld.DensityGeneratorOverworld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = DensityGeneratorOverworld.class, remap = false)
abstract class RiverWitness {
    @Inject(method = "modifyDensityMapSmoothingRivers", at = @At("HEAD"), allow = 1)
    private void before(int x, int z, int height, double[] field, CallbackInfo ci) {
        TerrainStages.capture(field);
    }

    @Inject(
            method = {"modifyDensityMapSmoothingRivers", "modifyDensityMapCarvingRivers"},
            at = @At("RETURN"),
            require = 2,
            allow = 2)
    private void after(int x, int z, int height, double[] field, CallbackInfo ci) {
        TerrainStages.capture(field);
    }
}
