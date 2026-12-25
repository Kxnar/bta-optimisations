package btaoptimisations.mixin.worldgen;

import btaoptimisations.worldgen.SurfaceGenerator;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.overworld.SurfaceGeneratorOverworld;
import net.minecraft.core.world.noise.Noise3D;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Soil, sand and the kinds of stone, see {@link SurfaceGenerator}. */
@Mixin(value = SurfaceGeneratorOverworld.class, remap = false)
abstract class SurfaceMixin {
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
    private void opt$generate(Chunk chunk, ChunkGeneratorResult result, CallbackInfo ci) {
        if (((Object) this).getClass() == SurfaceGeneratorOverworld.class
                && SurfaceGenerator.generate(
                        world, beachNoise, soilNoise, mainNoise, generateStoneVariants, chunk, result)) ci.cancel();
    }
}
