package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.RandomTickBands;
import dev.kxnar.bta.world.SectionPacketCodec;
import net.minecraft.core.world.chunk.ChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ChunkSection.class, remap = false)
abstract class SectionPacketMixin {
    @Unique
    private static final boolean opt$traceWire = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$packets, opt$writes;

    @Inject(method = "setChunkSectionData", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$decode(
            byte[] packet, int x, int y, int z, int ex, int ey, int ez, int start, CallbackInfoReturnable<Integer> ci) {
        if ((x | y | z) != 0 || ex != 16 || ey != 16 || ez != 16) return;
        ChunkSection section = (ChunkSection) (Object) this;
        // The bulk invalidation is idempotent even if TickBandWritesMixin ran first.
        if (section.chunk instanceof RandomTickBands bands) bands.btaopt$include(15L << (section.yPosition * 4));
        int end = SectionPacketCodec.read(section, packet, start);
        if (end < 0) return;
        if (opt$traceWire && ++opt$packets == 64) System.out.println("AUDIT section packets read=64");
        ci.setReturnValue(end);
    }

    @Inject(method = "getChunkSectionData", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$encode(
            byte[] packet, int x, int y, int z, int ex, int ey, int ez, int start, CallbackInfoReturnable<Integer> ci) {
        if ((x | y | z) != 0 || ex != 16 || ey != 16 || ez != 16) return;
        int end = SectionPacketCodec.write((ChunkSection) (Object) this, packet, start);
        if (end < 0) return;
        if (opt$traceWire && ++opt$writes == 64) System.out.println("AUDIT section packets written=64");
        ci.setReturnValue(end);
    }
}
