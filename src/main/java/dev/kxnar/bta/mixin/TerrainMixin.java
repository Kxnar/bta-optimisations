package dev.kxnar.bta.mixin;

import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=ChunkGeneratorResult.class, remap=false)
abstract class TerrainMixin {
    // Both call sites have already checked bounds and reduced y to its section coordinate.
    @Redirect(method={"getBlock", "setBlock"}, at=@At(value="INVOKE",
            target="Lnet/minecraft/core/world/chunk/ChunkSection;makeBlockIndex(III)I"), require=2, allow=2)
    private int opt$index(int x, int localY, int z) {
        return (localY << 8) | (z << 4) | x;
    }
}
