package dev.kxnar.bta.mixin;

import java.util.Arrays;
import dev.kxnar.bta.BaseTerrain;
import net.minecraft.core.world.chunk.Chunk;
import org.spongepowered.asm.mixin.injection.callback.*;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.biome.provider.*;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=ChunkGenerator.class, remap=false)
abstract class ClimateMixin {
    @Shadow @Final protected World world;
    @Unique private static final boolean opt$parallelSky=Runtime.getRuntime().availableProcessors()>=4
            && !Boolean.getBoolean("btaopt.disable.initialSky")
            && !net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("halplibe");

    @Redirect(method="generate",at=@At(value="INVOKE",target=
            "Lnet/minecraft/core/world/chunk/Chunk;recalcHeightmapAndLightmap()V"),allow=1)
    private void opt$sky(Chunk chunk) {
        if (!opt$parallelSky || world.getClass()!=WorldClient.class || !dev.kxnar.bta.Columns.initial(chunk))
            chunk.recalcHeightmapAndLightmap();
    }
    @Unique private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    @Inject(method="generate", at=@At(value="INVOKE", ordinal=3, target=
            "Lnet/minecraft/core/world/World;getBiomeProvider()Lnet/minecraft/core/world/biome/provider/BiomeProvider;"),
            locals=LocalCapture.CAPTURE_FAILHARD, allow=1)
    private void opt$prepare(int x, int z, CallbackInfoReturnable<Chunk> cir, Chunk chunk,
                             Biome[] biomes, int sectionY) {
        if (sectionY == 0) BaseTerrain.start(this,world,chunk);
    }

    // generate() populates the three private arrays immediately before its section loop.
    // The stock overworld provider would evaluate the very same 2D noise a further 16 times.
    @Redirect(method="generate", at=@At(value="INVOKE", target=
        "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getBiomes([Lnet/minecraft/core/world/biome/Biome;[D[D[DIIIIII)[Lnet/minecraft/core/world/biome/Biome;"), allow=1)
    private Biome[] opt$columns(BiomeProvider provider, Biome[] out, double[] heat, double[] humidity, double[] variety,
                                int x, int y, int z, int width, int height, int depth) {
        if (provider.getClass() != BiomeProviderOverworld.class || world.getClass() != WorldClient.class
                || width != 16 || height != 2 || depth != 16)
            return provider.getBiomes(out, heat, humidity, variety, x, y, z, width, height, depth);
        for (int dx = 0; dx < 16; dx++) for (int dz = 0; dz < 16; dz++) {
            int sample = dx * 16 + dz;
            for (int dy = 0; dy < 2; dy++) {
                // Java shifts the sum, including the section origin.
                double altitude = world.getWorldType().getYPercentage(world, (y + dy) << 3);
                out[dy * 256 + dz * 16 + dx] = provider.lookupBiome(
                        heat[sample], humidity[sample], altitude, variety[sample]);
            }
        }
        if (opt$audit) {
            double[] a = heat.clone(), b = humidity.clone(), c = variety.clone();
            Biome[] check = provider.getBiomes(null, a, b, c, x, y, z, width, height, depth);
            if (!Arrays.equals(a, heat) || !Arrays.equals(b, humidity) || !Arrays.equals(c, variety)
                    || !Arrays.equals(check, out)) throw new AssertionError("climate drift");
        }
        return out;
    }
}
