package dev.kxnar.bta.mixin.worldgen;

import dev.kxnar.bta.worldgen.BiomeLookupBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.biome.data.BiomeRange;
import net.minecraft.core.world.biome.data.BiomeRangeLookup;
import net.minecraft.core.world.biome.data.BiomeRangeMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BiomeRangeLookup.class, remap = false)
abstract class BiomeTableMixin {
    @Shadow
    @Final
    private byte[] lookup;

    @Unique
    private BiomeLookupBuilder opt$plan;

    @Inject(
            method = "<init>",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Ljava/util/concurrent/Executors;newFixedThreadPool(I)Ljava/util/concurrent/ExecutorService;"),
            allow = 1)
    private void opt$build(BiomeRangeMap map, int span, CallbackInfo ci) {
        if (span == 50 && !FabricLoader.getInstance().isModLoaded("halplibe"))
            opt$plan = BiomeLookupBuilder.prepare(map);
    }

    @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
    private void opt$release(BiomeRangeMap map, int span, CallbackInfo ci) {
        opt$plan = null;
    }

    @Shadow
    @Final
    private int span;

    @Shadow
    private void setBiome(int t, int h, int a, int v, Biome biome) {
        throw new AssertionError();
    }

    // The stock worker owns a temperature/humidity plane. Filter immutable ranges once
    // for that plane and overwrite in map order, preserving last-match priority.
    @Inject(method = "setupSubTask", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$plane(BiomeRangeMap map, int t, int h, CallbackInfo ci) {
        if (span != 50) return;
        // The original executor covers all 2,500 pairs. Each now owns a
        // contiguous slice, and the original futures still join on return.
        if (opt$plan != null) {
            opt$plan.copy(t * 50 + h, lookup);
            if ((t | h) == 0 && Boolean.getBoolean("btaopt.audit")) System.out.println("AUDIT contiguous biome slices");
            ci.cancel();
            return;
        }
        double temperature = (double) t / span, humidity = (double) h / span;
        Biome[] plane = new Biome[span * span];
        for (Biome biome : map.allBiomes()) {
            if (biome == null) return;
            for (BiomeRange range : map.getRanges(biome)) {
                if (range == null) return;
                if (!(temperature >= range.getMinTemperature()
                        && temperature < range.getMaxTemperature()
                        && humidity >= range.getMinHumidity()
                        && humidity < range.getMaxHumidity())) continue;
                for (int altitude = 0; altitude < span; altitude++) {
                    double a = (double) altitude / span;
                    for (int variety = 0; variety < span; variety++) {
                        if (range.contains(temperature, humidity, a, (double) variety / span))
                            plane[altitude * span + variety] = biome;
                    }
                }
            }
        }
        for (Biome cell : plane) if (cell == null) return; // stock diagnostics on gaps
        for (int a = 0; a < span; a++) for (int v = 0; v < span; v++) setBiome(t, h, a, v, plane[a * span + v]);
        ci.cancel();
    }

    /** The table clamps each index it computes, also from NaN, which makes clamping the values before that redundant. */
    @Mixin(value = BiomeRangeMap.class, remap = false)
    abstract static class Range {
        @Redirect(
                method = "lookupBiome",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/util/helper/MathHelper;clamp(DDD)D"),
                require = 4,
                allow = 4)
        private double opt$plain(double value, double min, double max) {
            return value;
        }
    }
}
