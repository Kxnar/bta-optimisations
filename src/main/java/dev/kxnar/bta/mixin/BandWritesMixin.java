package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TickBands;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value = ChunkSection.class, remap = false)
abstract class BandWritesMixin {
    @Shadow
    @Final
    public Chunk chunk;

    @Shadow
    public int yPosition;

    // Mark before mutation. Exceptions and removals can only leave redundant checks.
    @Inject(method = "setBlockId", at = @At("HEAD"), allow = 1)
    private void opt$place(ChunkSectionTilePosc cell, int id, CallbackInfo ci) {
        if (!(chunk instanceof TickBands mask) || mask.btaopt$bands() == -1L || !Blocks.shouldTick[id & 0x3fff]) return;
        if (cell == null || cell.getClass() != net.minecraft.core.world.pos.ChunkSectionTilePos.class)
            mask.btaopt$include(15L << (yPosition * 4));
        else mask.btaopt$include(1L << (yPosition * 4 + (cell.y() >> 2)));
    }

    @Inject(method = "setChunkSectionData", at = @At("HEAD"), allow = 1)
    private void opt$replace(CallbackInfoReturnable<Integer> cir) {
        if (chunk instanceof TickBands mask) mask.btaopt$include(15L << (yPosition * 4));
    }
}
