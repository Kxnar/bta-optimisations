package btaoptimisations.mixin.world;

import btaoptimisations.world.SectionPacketCodec;
import net.minecraft.core.world.chunk.ChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Columns from a server, see {@link SectionPacketCodec}. */
@Mixin(value = ChunkSection.class, remap = false)
abstract class SectionPacketMixin {
    @Inject(method = "setChunkSectionData", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$readWholeSection(
            byte[] packet,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            int start,
            CallbackInfoReturnable<Integer> cir) {
        ChunkSection section = (ChunkSection) (Object) this;
        boolean whole = (minX | minY | minZ) == 0 && maxX == 16 && maxY == 16 && maxZ == 16;
        if (!whole || section.getClass() != ChunkSection.class) return;
        int end = SectionPacketCodec.read(section, packet, start);
        if (end >= 0) cir.setReturnValue(end);
    }
}
