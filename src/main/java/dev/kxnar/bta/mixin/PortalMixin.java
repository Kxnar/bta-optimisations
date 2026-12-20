package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Cells;
import net.minecraft.core.world.PortalHandler;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=PortalHandler.class, remap=false)
abstract class PortalMixin {
    @Redirect(method="attemptToTeleportToClosestPortal", at=@At(value="INVOKE",
            target="Lnet/minecraft/core/world/chunk/Chunk;getBlockId(Lnet/minecraft/core/world/pos/ChunkTilePosc;)I"), require=2, allow=2)
    private int opt$scan(Chunk chunk, ChunkTilePosc pos) {
        return Cells.block(chunk, pos);
    }
}
