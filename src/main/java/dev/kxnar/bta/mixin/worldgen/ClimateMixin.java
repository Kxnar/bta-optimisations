package dev.kxnar.bta.mixin.worldgen;

import dev.kxnar.bta.world.ChunkMemoryPool;
import dev.kxnar.bta.worldgen.WorkerWorld;
import java.util.Arrays;
import net.minecraft.client.world.WorldClient;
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

@Mixin(value = ChunkGenerator.class, remap = false)
abstract class ClimateMixin {
    @Shadow
    @Final
    protected World world;

    @Unique
    private static final ThreadLocal<Chunk> opt$building = new ThreadLocal<>();

    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "NEW",
                            target = "(Lnet/minecraft/core/world/World;II)Lnet/minecraft/core/world/chunk/Chunk;"),
            allow = 1)
    private Chunk opt$chunk(World world, int x, int z) {
        Chunk chunk = ChunkMemoryPool.takeChunk(world, x, z);
        opt$building.set(chunk);
        return chunk;
    }

    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getTemperatures([DIIII)[D"),
            allow = 1)
    private double[] opt$temp(BiomeProvider provider, double[] out, int x, int z, int xs, int zs) {
        Chunk chunk = opt$building.get();
        return provider.getTemperatures(chunk != null ? chunk.temperature : out, x, z, xs, zs);
    }

    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getHumidities([DIIII)[D"),
            allow = 1)
    private double[] opt$humid(BiomeProvider provider, double[] out, int x, int z, int xs, int zs) {
        Chunk chunk = opt$building.get();
        return provider.getHumidities(chunk != null ? chunk.humidity : out, x, z, xs, zs);
    }

    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getVarieties([DIIII)[D"),
            allow = 1)
    private double[] opt$variety(BiomeProvider provider, double[] out, int x, int z, int xs, int zs) {
        Chunk chunk = opt$building.get();
        opt$building.set(null);
        return provider.getVarieties(chunk != null ? chunk.variety : out, x, z, xs, zs);
    }

    // A worker lights the finished column in one pass once its neighbours are decorated.
    @Redirect(
            method = "generate",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/Chunk;recalcHeightmapAndLightmap()V"),
            allow = 1)
    private void opt$sky(Chunk chunk) {
        if (world instanceof WorkerWorld) chunk.recalcHeightmapOnly();
        else chunk.recalcHeightmapAndLightmap();
    }

    @Unique
    private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    // generate() populates the three private arrays immediately before its section loop.
    // The stock overworld provider would evaluate the very same 2D noise a further 16 times.
    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getBiomes([Lnet/minecraft/core/world/biome/Biome;[D[D[DIIIIII)[Lnet/minecraft/core/world/biome/Biome;"),
            allow = 1)
    private Biome[] opt$columns(
            BiomeProvider provider,
            Biome[] out,
            double[] heat,
            double[] humidity,
            double[] variety,
            int x,
            int y,
            int z,
            int width,
            int height,
            int depth) {
        if (provider.getClass() != BiomeProviderOverworld.class
                || world.getClass() != WorldClient.class && !(world instanceof WorkerWorld)
                || width != 16
                || height != 2
                || depth != 16) return provider.getBiomes(out, heat, humidity, variety, x, y, z, width, height, depth);
        for (int dy = 0; dy < 2; dy++) {
            // Java shifts the sum, including the section origin.
            double altitude = world.getWorldType().getYPercentage(world, (y + dy) << 3);
            for (int dx = 0; dx < 16; dx++)
                for (int dz = 0; dz < 16; dz++) {
                    int sample = dx * 16 + dz;
                    out[dy * 256 + dz * 16 + dx] =
                            provider.lookupBiome(heat[sample], humidity[sample], altitude, variety[sample]);
                }
        }
        if (opt$audit) {
            double[] a = heat.clone(), b = humidity.clone(), c = variety.clone();
            Biome[] check = provider.getBiomes(null, a, b, c, x, y, z, width, height, depth);
            if (!Arrays.equals(a, heat)
                    || !Arrays.equals(b, humidity)
                    || !Arrays.equals(c, variety)
                    || !Arrays.equals(check, out)) throw new AssertionError("climate drift");
        }
        return out;
    }

    @Unique
    private Biome opt$biome;

    @Unique
    private int opt$id;

    // BTA searches its list of biomes for each of the 8192 cells.
    @Redirect(
            method = "generate",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/data/registry/Registry;getNumericIdOfItem(Ljava/lang/Object;)I"),
            allow = 1)
    private int opt$number(Registry<Object> registry, Object item) {
        // A worker owns its generator.
        if (!(world instanceof WorkerWorld)) return registry.getNumericIdOfItem(item);
        if (item != opt$biome || item == null) {
            opt$id = registry.getNumericIdOfItem(item);
            opt$biome = (Biome) item;
        }
        return opt$id;
    }
}
