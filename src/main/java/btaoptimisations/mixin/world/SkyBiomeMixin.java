package btaoptimisations.mixin.world;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.biome.provider.BiomeProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The biome around the camera, for the colour of the sky and the fog. BTA works it out from noise in every frame.
 * This does so when the camera gets to another block.
 */
@Mixin(value = WorldClient.class, remap = false)
abstract class SkyBiomeMixin {
    @Unique
    private BiomeProvider opt$provider;

    @Unique
    private Biome opt$biome;

    @Unique
    private int opt$x, opt$y, opt$z;

    @WrapOperation(
            method = "getSkyColor",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/biome/provider/BiomeProvider;getBiome(III)Lnet/minecraft/core/world/biome/Biome;"),
            allow = 1)
    private Biome opt$rememberBiome(BiomeProvider provider, int x, int y, int z, Operation<Biome> get) {
        if (opt$biome == null || provider != opt$provider || x != opt$x || y != opt$y || z != opt$z) {
            opt$biome = get.call(provider, x, y, z);
            opt$provider = provider;
            opt$x = x;
            opt$y = y;
            opt$z = z;
        }
        return opt$biome;
    }
}
