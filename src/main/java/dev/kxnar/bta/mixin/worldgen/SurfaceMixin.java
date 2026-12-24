package dev.kxnar.bta.mixin.worldgen;

import dev.kxnar.bta.worldgen.SurfaceGenerator;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.overworld.SurfaceGeneratorOverworld;
import net.minecraft.core.world.noise.Noise3D;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SurfaceGeneratorOverworld.class, remap = false)
abstract class SurfaceMixin {
    @Unique
    private static final boolean opt$fastSurface =
            !FabricLoader.getInstance().isModLoaded("halplibe") && !Boolean.getBoolean("btaopt.disable.fastSurface");

    @Shadow
    @Final
    private World world;

    @Shadow
    @Final
    private Noise3D beachNoise;

    @Shadow
    @Final
    private Noise3D soilNoise;

    @Shadow
    @Final
    private Noise3D mainNoise;

    @Shadow
    @Final
    private boolean generateStoneVariants;

    @Inject(method = "generateSurface", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$surface(Chunk chunk, ChunkGeneratorResult result, CallbackInfo ci) {
        if (((Object) this).getClass() != SurfaceGeneratorOverworld.class || !opt$fastSurface) return;
        if (SurfaceGenerator.generate(world, beachNoise, soilNoise, mainNoise, generateStoneVariants, chunk, result))
            ci.cancel();
    }

    @Redirect(
            method = "generateSurface",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;getBlockBiome(III)Lnet/minecraft/core/world/biome/Biome;"),
            allow = 1)
    private Biome opt$biome(Chunk chunk, int x, int y, int z) {
        if (chunk.getClass() != Chunk.class || (y & ~255) != 0 || ((x | z) & ~15) != 0)
            return chunk.getBlockBiome(x, y, z);
        ChunkSection section = chunk.getSection(y >> 4);
        if (section.getClass() != ChunkSection.class) return chunk.getBlockBiome(x, y, z);
        byte id = section.biome[((y & 8) << 5) | z << 4 | x];
        return id < 0 ? null : Registries.BIOMES.getItemByNumericId(id);
    }
}
