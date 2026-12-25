package btaoptimisations.mixin.world;

import btaoptimisations.world.BlockCells;
import btaoptimisations.world.ChunkHooks;
import btaoptimisations.world.RandomTickBands;
import btaoptimisations.worldgen.WorkerWorld;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Adds what {@link ChunkHooks} has to a column, and leaves its light alone in a {@link WorkerWorld}. There a
 * column gets its light all at once when its surroundings are final.
 */
@Mixin(value = Chunk.class, remap = false)
abstract class ChunkHooksMixin implements ChunkHooks {
    @Shadow
    @Final
    @Mutable
    public World world;

    @Unique
    private int opt$edits;

    @Unique
    private boolean opt$ignoresLoading;

    @Unique
    private long opt$tickBands = RandomTickBands.UNKNOWN;

    /** Workers read this while others replace it. */
    @Unique
    private volatile byte[] opt$unlitLava;

    @Override
    public void btaopt$setWorld(World world) {
        this.world = world;
    }

    @Override
    public int btaopt$edits() {
        return opt$edits;
    }

    @Override
    public void btaopt$countEdit() {
        opt$edits++;
    }

    @Override
    public boolean btaopt$ignoresLoading() {
        return opt$ignoresLoading;
    }

    @Override
    public void btaopt$setIgnoresLoading(boolean value) {
        opt$ignoresLoading = value;
    }

    @Override
    public long btaopt$tickBands() {
        return opt$tickBands;
    }

    @Override
    public void btaopt$setTickBands(long bands) {
        opt$tickBands = bands;
    }

    @Override
    public byte[] btaopt$unlitLava() {
        return opt$unlitLava;
    }

    @Override
    public void btaopt$setUnlitLava(byte[] light) {
        opt$unlitLava = light;
    }

    @Override
    public void btaopt$reset() {
        opt$edits = 0;
        opt$ignoresLoading = false;
        opt$tickBands = RandomTickBands.UNKNOWN;
        opt$unlitLava = null;
    }

    @Inject(
            method = "setBlockIdData(Lnet/minecraft/core/world/pos/ChunkTilePosc;IIZ)Z",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/ChunkSection;setBlockId(Lnet/minecraft/core/world/pos/ChunkSectionTilePosc;I)V"),
            allow = 1)
    private void opt$onEdit(ChunkTilePosc pos, int id, int data, boolean raw, CallbackInfoReturnable<Boolean> cir) {
        opt$edits++;
    }

    @Inject(method = "checkForLightGaps", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$onlyLightWhenFinished(CallbackInfo ci) {
        if (world instanceof WorkerWorld) ci.cancel();
    }

    @Inject(method = "lightGaps", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$onlyNoteTheHeight(int x, int z, CallbackInfo ci) {
        if (!(world instanceof WorkerWorld worker)) return;
        ci.cancel();
        worker.heightChanged((Chunk) (Object) this, x, z);
    }

    /** A new block that reacts to random ticks. The rest is known from when the column was finished. */
    @Mixin(value = ChunkSection.class, remap = false)
    abstract static class Section {
        @Shadow
        @Final
        public Chunk chunk;

        @Shadow
        public int yPosition;

        @Inject(method = "setBlockId", at = @At("HEAD"), allow = 1)
        private void opt$noteTickBand(ChunkSectionTilePosc pos, int id, CallbackInfo ci) {
            if (!Blocks.shouldTick[id & BlockCells.ID_MASK] || !(chunk instanceof ChunkHooks hooks)) return;
            long band = RandomTickBands.bandOf(yPosition * 16 + (pos.y() & 15));
            hooks.btaopt$setTickBands(hooks.btaopt$tickBands() | band);
        }
    }
}
