package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.RandomTickBands;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkSectionTilePos;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ChunkSection.class, remap = false)
abstract class TickBandWritesMixin {
    @Shadow
    @Final
    public Chunk chunk;

    @Shadow
    public int yPosition;

    // Mark before mutation. Exceptions and removals can only leave redundant checks.
    @Inject(method = "setBlockId", at = @At("HEAD"), allow = 1)
    private void opt$place(ChunkSectionTilePosc cell, int id, CallbackInfo ci) {
        if (!(chunk instanceof RandomTickBands mask)
                || mask.btaopt$bands() == -1L
                || !Blocks.shouldTick[id & BlockCells.ID_MASK]) return;
        if (cell == null || cell.getClass() != ChunkSectionTilePos.class) mask.btaopt$include(15L << (yPosition * 4));
        else mask.btaopt$include(1L << (yPosition * 4 + (cell.y() >> 2)));
    }

    @Inject(method = "setChunkSectionData", at = @At("HEAD"), allow = 1)
    private void opt$replace(CallbackInfoReturnable<Integer> cir) {
        if (chunk instanceof RandomTickBands mask) mask.btaopt$include(15L << (yPosition * 4));
    }
}
