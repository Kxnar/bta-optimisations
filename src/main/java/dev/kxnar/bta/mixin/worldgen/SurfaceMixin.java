package dev.kxnar.bta.mixin.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.worldgen.GeneratedBlocks;
import dev.kxnar.bta.worldgen.SurfaceGenerator;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.overworld.SurfaceGeneratorOverworld;
import net.minecraft.core.world.noise.Noise3D;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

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

    @WrapMethod(method = "generateSurface")
    private void opt$generate(Chunk chunk, ChunkGeneratorResult result, Operation<Void> original) {
        if (((Object) this).getClass() == SurfaceGeneratorOverworld.class) {
            var expected = Audit.ON ? GeneratedBlocks.copy(result) : null;
            if (SurfaceGenerator.generate(
                    world, beachNoise, soilNoise, mainNoise, generateStoneVariants, chunk, result)) {
                if (Audit.ON) {
                    original.call(chunk, expected);
                    Audit.check(
                            "surface blocks", GeneratedBlocks.of(expected).btaopt$sameAs(GeneratedBlocks.of(result)));
                }
                return;
            }
        }
        original.call(chunk, result);
    }
}
