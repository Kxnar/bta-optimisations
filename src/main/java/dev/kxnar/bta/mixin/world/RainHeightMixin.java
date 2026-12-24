package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.BlockCells;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.material.Materials;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

@Mixin(value = World.class, remap = false)
abstract class RainHeightMixin {
    // Capture after the original provider call, before the local x/z masks. Rain and snowfall
    // query 441 columns a frame. Empty storage can skip an entire 16-cell descent.
    @Inject(
            method = "findTopSolidBlock",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;getHeightBlocks()I"),
            locals = LocalCapture.CAPTURE_FAILHARD,
            cancellable = true,
            allow = 1)
    private void opt$surface(int x, int z, CallbackInfoReturnable<Integer> cir, Chunk chunk) {
        if (((Object) this).getClass() != WorldClient.class
                || chunk.getClass() != Chunk.class
                || Materials.AIR.blocksMotion()
                || Materials.AIR.isLiquid()) return;
        int column = (z & 15) << 4 | (x & 15);
        for (int level = 15; level >= 0; level--) {
            ChunkSection section = chunk.getSection(level);
            if (section.getClass() != ChunkSection.class) return;
            short[] blocks = section.blocks;
            if (blocks == null) continue;
            for (int row = 15; row >= (level == 0 ? 1 : 0); row--) {
                int id = blocks[row << 8 | column] & BlockCells.ID_MASK;
                if (id == 0) continue;
                var material = Blocks.blocksList[id].getMaterial();
                if (material.blocksMotion() || material.isLiquid()) {
                    cir.setReturnValue(16 * level + row + 1);
                    return;
                }
            }
        }
        cir.setReturnValue(-1);
    }
}
