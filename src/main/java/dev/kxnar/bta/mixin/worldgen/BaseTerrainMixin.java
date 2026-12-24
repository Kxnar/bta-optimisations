package dev.kxnar.bta.mixin.worldgen;

import dev.kxnar.bta.worldgen.BaseTerrain;
import dev.kxnar.bta.worldgen.WorkerWorld;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.LargeFeature;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.ChunkGeneratorPerlin;
import net.minecraft.core.world.generate.chunk.perlin.TerrainGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = ChunkGeneratorPerlin.class, remap = false)
abstract class BaseTerrainMixin {
    @Redirect(
            method = "doBlockGeneration",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/generate/chunk/perlin/TerrainGenerator;generateTerrain(Lnet/minecraft/core/world/chunk/Chunk;[D)Lnet/minecraft/core/world/generate/chunk/ChunkGeneratorResult;"),
            allow = 1)
    private ChunkGeneratorResult opt$terrain(TerrainGenerator generator, Chunk chunk, double[] density) {
        if (chunk.world instanceof WorkerWorld site) site.beginTerrain(chunk);
        return BaseTerrain.generate(generator, chunk, density);
    }

    @Redirect(
            method = "doBlockGeneration",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/generate/LargeFeature;generate(Lnet/minecraft/core/world/World;IILnet/minecraft/core/world/generate/chunk/ChunkGeneratorResult;)V"),
            allow = 1)
    private void opt$feature(LargeFeature feature, World world, int x, int z, ChunkGeneratorResult result) {
        if (world instanceof WorkerWorld site) site.generateFeature(feature, x, z, result);
        else feature.generate(world, x, z, result);
    }
}
