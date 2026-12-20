package dev.kxnar.bta.mixin;

import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.biome.data.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=BiomeRangeLookup.class, remap=false)
abstract class BiomeMixin {
    @Shadow @Final private int span;
    @Shadow private void setBiome(int t, int h, int a, int v, Biome biome) {
        throw new AssertionError();
    }

    // The stock worker owns a temperature/humidity plane. Filter immutable ranges once
    // for that plane and overwrite in map order, preserving last-match priority.
    @Inject(method="setupSubTask", at=@At("HEAD"), cancellable=true, allow=1)
    private void opt$plane(BiomeRangeMap map, int t, int h, CallbackInfo ci) {
        if (span != 50) return;
        double temperature = (double)t / span, humidity = (double)h / span;
        Biome[] plane = new Biome[span * span];
        for (Biome biome : map.allBiomes()) {
            if (biome == null) return;
            for (BiomeRange range : map.getRanges(biome)) {
                if (range == null) return;
                if (!(temperature >= range.getMinTemperature() && temperature < range.getMaxTemperature()
                        && humidity >= range.getMinHumidity() && humidity < range.getMaxHumidity())) continue;
                for (int altitude = 0; altitude < span; altitude++) {
                    double a = (double)altitude / span;
                    for (int variety = 0; variety < span; variety++) {
                        if (range.contains(temperature, humidity, a, (double)variety / span))
                            plane[altitude * span + variety] = biome;
                    }
                }
            }
        }
        for (Biome cell : plane) if (cell == null) return; // stock diagnostics on gaps
        for (int a = 0; a < span; a++)
            for (int v = 0; v < span; v++)
                setBiome(t, h, a, v, plane[a * span + v]);
        ci.cancel();
    }
}
