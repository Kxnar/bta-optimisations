package btaoptimisations.mixin.world;

import btaoptimisations.world.BlockCells;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.material.Material;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Where rain lands. BTA asks for 441 places in every frame and goes down from the sky block by block. */
@Mixin(value = World.class, remap = false)
abstract class RainHeightMixin {
    @Shadow
    public abstract Chunk getChunkFromBlockCoords(int x, int z);

    @Inject(method = "findTopSolidBlock", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$skipSectionsOfAir(int x, int z, CallbackInfoReturnable<Integer> cir) {
        if (((Object) this).getClass() != WorldClient.class) return;
        Chunk chunk = getChunkFromBlockCoords(x, z);
        if (chunk.getClass() != Chunk.class) return;
        int column = (z & 15) << 4 | x & 15;
        // As in BTA the lowest block does not count.
        for (int y = 255; y > 0; y--) {
            short[] blocks = chunk.getSection(y >> 4).blocks;
            if (blocks == null) {
                // The bottom of this section. The loop continues below it.
                y &= ~15;
                continue;
            }
            int id = blocks[(y & 15) << 8 | column] & BlockCells.ID_MASK;
            if (id == 0) continue;
            Material material = Blocks.blocksList[id].getMaterial();
            if (material.blocksMotion() || material.isLiquid()) {
                cir.setReturnValue(y + 1);
                return;
            }
        }
        cir.setReturnValue(-1);
    }
}
