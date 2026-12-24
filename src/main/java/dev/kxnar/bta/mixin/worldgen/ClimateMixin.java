package dev.kxnar.bta.mixin.worldgen;

import com.llamalad7.mixinextras.sugar.Local;
import dev.kxnar.bta.world.ChunkMemoryPool;
import dev.kxnar.bta.worldgen.WorkerWorld;
import java.util.Arrays;
import net.minecraft.core.data.registry.Registry;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.biome.provider.BiomeProvider;
import net.minecraft.core.world.biome.provider.BiomeProviderOverworld;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The first steps of a new column: the memory for it, its climate, and the light at the end. */
@Mixin(value = ChunkGenerator.class, remap = false)
abstract class ClimateMixin {
    @Shadow
    @Final
    protected World world;

    @Unique
    private static final boolean opt$AUDIT = Boolean.getBoolean("btaopt.audit");

    /** The last biome that {@link #opt$idOf} was asked for, and its id. */
    @Unique
    private Biome opt$lastBiome;

    @Unique
    private int opt$lastId;

    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "NEW",
                            target = "(Lnet/minecraft/core/world/World;II)Lnet/minecraft/core/world/chunk/Chunk;"),
            allow = 1)
    private Chunk opt$takeFromPool(World world, int x, int z) {
        return ChunkMemoryPool.takeChunk(world, x, z);
    }

    // The next three write into the arrays that the column has already.

    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getTemperatures([DIIII)[D"),
            allow = 1)
    private double[] opt$getTemperatures(
            BiomeProvider provider, double[] out, int x, int z, int sizeX, int sizeZ, @Local Chunk chunk) {
        return provider.getTemperatures(chunk.temperature, x, z, sizeX, sizeZ);
    }

    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getHumidities([DIIII)[D"),
            allow = 1)
    private double[] opt$getHumidities(
            BiomeProvider provider, double[] out, int x, int z, int sizeX, int sizeZ, @Local Chunk chunk) {
        return provider.getHumidities(chunk.humidity, x, z, sizeX, sizeZ);
    }

    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getVarieties([DIIII)[D"),
            allow = 1)
    private double[] opt$getVarieties(
            BiomeProvider provider, double[] out, int x, int z, int sizeX, int sizeZ, @Local Chunk chunk) {
        return provider.getVarieties(chunk.variety, x, z, sizeX, sizeZ);
    }

    /**
     * The biomes of one section. BTA works the climate of the column out again for each of the 16, although only
     * the altitude is different.
     */
    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getBiomes([Lnet/minecraft/core/world/biome/Biome;[D[D[DIIIIII)[Lnet/minecraft/core/world/biome/Biome;"),
            allow = 1)
    private Biome[] opt$getBiomes(
            BiomeProvider provider,
            Biome[] out,
            double[] temperatures,
            double[] humidities,
            double[] varieties,
            int x,
            int y,
            int z,
            int sizeX,
            int sizeY,
            int sizeZ) {
        if (provider.getClass() != BiomeProviderOverworld.class)
            return provider.getBiomes(out, temperatures, humidities, varieties, x, y, z, sizeX, sizeY, sizeZ);
        for (int dy = 0; dy < sizeY; dy++) {
            double altitude = world.getWorldType().getYPercentage(world, (y + dy) << 3);
            for (int dx = 0; dx < sizeX; dx++)
                for (int dz = 0; dz < sizeZ; dz++) {
                    int i = dx * sizeZ + dz;
                    out[(dy * sizeZ + dz) * sizeX + dx] =
                            provider.lookupBiome(temperatures[i], humidities[i], altitude, varieties[i]);
                }
        }
        if (opt$AUDIT) {
            Biome[] original = provider.getBiomes(
                    null, temperatures.clone(), humidities.clone(), varieties.clone(), x, y, z, sizeX, sizeY, sizeZ);
            if (!Arrays.equals(original, out)) throw new AssertionError("different biomes at " + x + "," + z);
        }
        return out;
    }

    /** BTA searches its list of biomes for each of 8,192 cells. Neighbouring cells mostly have the same one. */
    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/data/registry/Registry;getNumericIdOfItem(Ljava/lang/Object;)I"),
            allow = 1)
    private int opt$idOf(Registry<Object> registry, Object biome) {
        // Only the generator of a worker is certain to be used by one thread.
        if (!(world instanceof WorkerWorld)) return registry.getNumericIdOfItem(biome);
        if (biome != opt$lastBiome || biome == null) {
            opt$lastId = registry.getNumericIdOfItem(biome);
            opt$lastBiome = (Biome) biome;
        }
        return opt$lastId;
    }

    /** A worker lights a column all at once when its surroundings are final. */
    @Redirect(
            method = "generate",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/Chunk;recalcHeightmapAndLightmap()V"),
            allow = 1)
    private void opt$onlyFindHeights(Chunk chunk) {
        if (world instanceof WorkerWorld) chunk.recalcHeightmapOnly();
        else chunk.recalcHeightmapAndLightmap();
    }
}
