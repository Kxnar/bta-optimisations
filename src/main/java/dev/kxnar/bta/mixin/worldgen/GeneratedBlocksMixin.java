package dev.kxnar.bta.mixin.worldgen;

import dev.kxnar.bta.worldgen.BaseTerrain;
import java.util.Arrays;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = ChunkGeneratorResult.class, remap = false)
abstract class GeneratedBlocksMixin implements BaseTerrain.Destination {
    @Shadow
    @Final
    private short[][] sectionBlocksArray;

    @Shadow
    @Final
    private int[] numBlocksInSectionArray;

    public short[][] btaopt$blocks() {
        return sectionBlocksArray;
    }

    public int[] btaopt$counts() {
        return numBlocksInSectionArray;
    }

    public boolean btaopt$exact(short[][] blocks, int[] counts) {
        return Arrays.equals(numBlocksInSectionArray, counts) && Arrays.deepEquals(sectionBlocksArray, blocks);
    }

    public void btaopt$install(short[][] blocks, int[] counts) {
        System.arraycopy(blocks, 0, sectionBlocksArray, 0, 16);
        System.arraycopy(counts, 0, numBlocksInSectionArray, 0, 16);
    }

    // Both call sites have already checked bounds and reduced y to its section coordinate.
    @Redirect(
            method = {"getBlock", "setBlock"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/ChunkSection;makeBlockIndex(III)I"),
            require = 2,
            allow = 2)
    private int opt$index(int x, int localY, int z) {
        return (localY << 8) | (z << 4) | x;
    }
}
