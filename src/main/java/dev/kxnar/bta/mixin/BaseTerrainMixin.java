package dev.kxnar.bta.mixin;

import dev.kxnar.bta.BaseTerrain;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=ChunkGeneratorPerlin.class, remap=false)
abstract class BaseTerrainMixin implements BaseTerrain.Source {
    @Shadow @Final private TerrainGenerator terrainGenerator;
    @Unique private final BaseTerrain.Pages opt$pages=Boolean.getBoolean("btaopt.terrainCache")
            ? new BaseTerrain.Pages() : null;
    public BaseTerrain.Pages btaopt$pages() { return opt$pages; }
    public TerrainGenerator btaopt$generator() { return terrainGenerator; }

    @Redirect(method="doBlockGeneration", at=@At(value="INVOKE", target=
            "Lnet/minecraft/core/world/generate/chunk/perlin/DensityGenerator;generateDensityMap(Lnet/minecraft/core/world/chunk/Chunk;)[D"), allow=1)
    private double[] opt$density(DensityGenerator generator, Chunk chunk) {
        if (chunk instanceof BaseTerrain.Slot slot && slot.btaopt$pending() != null)
            return slot.btaopt$pending().density(generator,chunk);
        return generator.generateDensityMap(chunk);
    }

    @Redirect(method="doBlockGeneration", at=@At(value="INVOKE", target=
            "Lnet/minecraft/core/world/generate/chunk/perlin/TerrainGenerator;generateTerrain(Lnet/minecraft/core/world/chunk/Chunk;[D)Lnet/minecraft/core/world/generate/chunk/ChunkGeneratorResult;"), allow=1)
    private ChunkGeneratorResult opt$materialize(TerrainGenerator generator, Chunk chunk, double[] density) {
        // The priority caller and ChunkGenThread share this object. generateTerrain()
        // reseeds one mutable Random before drawing for every cell. Protect both the
        // fallback and the Java audit. The prepared path uses its own seeded state.
        if (generator.getClass() != net.minecraft.core.world.generate.chunk.perlin.overworld.TerrainGeneratorOverworld.class)
            return generator.generateTerrain(chunk,density);
        synchronized (generator) {
            if (chunk instanceof BaseTerrain.Slot slot && slot.btaopt$pending() != null) {
                var pending = slot.btaopt$pending();
                slot.btaopt$pending(null);
                return pending.finish(generator,chunk,density);
            }
            return generator.generateTerrain(chunk,density);
        }
    }
}
