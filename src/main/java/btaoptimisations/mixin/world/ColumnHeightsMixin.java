package btaoptimisations.mixin.world;

import btaoptimisations.world.BlockCells;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The highest block of each block column that light does not get through. BTA goes down from the top one block at
 * a time. This skips sections of air, which most of a column is.
 */
@Mixin(value = Chunk.class, remap = false)
abstract class ColumnHeightsMixin {
    @Shadow
    @Final
    protected ChunkSection[] sections;

    @Shadow
    public short[] heightMap;

    @Shadow
    public int averageBlockHeight;

    @Shadow
    public boolean isModified;

    @Inject(method = "recalcHeightmapOnly", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$findHeights(CallbackInfo ci) {
        if (((Object) this).getClass() != Chunk.class) return;
        for (ChunkSection section : sections) if (section.getClass() != ChunkSection.class) return;
        ci.cancel();
        int sum = 0;
        for (int column = 0; column < 256; column++) {
            int height = opt$heightOf(column);
            heightMap[column] = (short) height;
            sum += height;
        }
        averageBlockHeight = sum / 256;
        isModified = true;
    }

    /** As in BTA the highest block of the world does not count. {@code column} is z * 16 + x, see {@link BlockCells#index}. */
    @Unique
    private int opt$heightOf(int column) {
        for (int y = 254; y >= 0; y--) {
            short[] blocks = sections[y >> 4].blocks;
            // Clearing the lowest four bits goes to the bottom of this section, and the loop continues below it.
            if (blocks == null) y &= ~15;
            else if (Blocks.lightBlock[blocks[(y & 15) << 8 | column] & BlockCells.ID_MASK] != 0) return y + 1;
        }
        return 0;
    }
}
