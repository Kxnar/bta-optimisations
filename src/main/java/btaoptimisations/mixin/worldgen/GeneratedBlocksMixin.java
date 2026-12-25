package btaoptimisations.mixin.worldgen;

import btaoptimisations.worldgen.GeneratedBlocks;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Gives access to the fields in {@link GeneratedBlocks}. */
@Mixin(value = ChunkGeneratorResult.class, remap = false)
abstract class GeneratedBlocksMixin implements GeneratedBlocks {
    @Shadow
    @Final
    private short[][] sectionBlocksArray;

    @Shadow
    @Final
    private int[] numBlocksInSectionArray;

    @Override
    public short[][] btaopt$blocks() {
        return sectionBlocksArray;
    }

    @Override
    public int[] btaopt$counts() {
        return numBlocksInSectionArray;
    }
}
