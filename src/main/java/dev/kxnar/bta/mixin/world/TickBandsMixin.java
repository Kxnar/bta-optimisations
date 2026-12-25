package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.RandomTickBands;
import net.minecraft.client.world.WorldClient;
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

@Mixin(value = Chunk.class, remap = false)
abstract class TickBandsMixin implements RandomTickBands {
    @Unique
    private long opt$bands = -1L;

    @Unique
    private boolean opt$seeded;

    @Shadow
    @Final
    protected ChunkSection[] sections;

    public long btaopt$bands() {
        return opt$bands;
    }

    public void btaopt$include(long bits) {
        opt$bands |= bits;
    }

    public void btaopt$seed(long bits) {
        opt$bands = bits;
        opt$seeded = true;
    }

    public void btaopt$resetBands() {
        opt$bands = -1L;
        opt$seeded = false;
    }

    // A chunk is seeded only after the generator or region reader relinquishes the arrays.
    @Inject(method = "onLoad", at = @At("RETURN"), allow = 1)
    private void opt$initial(CallbackInfo ci) {
        Chunk chunk = (Chunk) (Object) this;
        if (opt$seeded) {
            opt$seeded = false;
            if (chunk.getClass() == Chunk.class
                    && chunk.world.getClass() == WorldClient.class
                    && !Blocks.shouldTick[0]
                    && sections.length == 16) return;
        }
        opt$bands = -1L;
        if (chunk.getClass() != Chunk.class
                || chunk.world.getClass() != WorldClient.class
                || Blocks.shouldTick[0]
                || sections.length != 16) return;
        long present = 0;
        for (int i = 0; i < sections.length; i++) {
            var section = sections[i];
            if (section.getClass() != ChunkSection.class || section.yPosition != i || section.chunk != chunk) return;
            present |= (long) RandomTickBands.flags(section.blocks, Blocks.shouldTick) << (i << 2);
        }
        opt$bands = present;
    }

    @Inject(
            method = {"fixMissingBlocks", "onUnload"},
            at = @At("HEAD"),
            require = 2,
            allow = 2)
    private void opt$forget(CallbackInfo ci) {
        opt$bands = -1L;
        opt$seeded = false;
    }
}
