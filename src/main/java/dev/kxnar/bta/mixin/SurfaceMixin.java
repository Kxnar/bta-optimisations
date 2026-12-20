package dev.kxnar.bta.mixin;

import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.generate.chunk.perlin.overworld.SurfaceGeneratorOverworld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=SurfaceGeneratorOverworld.class, remap=false)
abstract class SurfaceMixin {
    @Redirect(method="generateSurface", at=@At(value="INVOKE", target=
        "Lnet/minecraft/core/world/chunk/Chunk;getBlockBiome(III)Lnet/minecraft/core/world/biome/Biome;"), allow=1)
    private Biome opt$biome(Chunk chunk, int x, int y, int z) {
        if (chunk.getClass() != Chunk.class || (y & ~255) != 0 || ((x | z) & ~15) != 0)
            return chunk.getBlockBiome(x, y, z);
        ChunkSection section = chunk.getSection(y >> 4);
        if (section.getClass() != ChunkSection.class) return chunk.getBlockBiome(x, y, z);
        byte id = section.biome[((y & 8) << 5) | z << 4 | x];
        return id < 0 ? null : Registries.BIOMES.getItemByNumericId(id);
    }
}
