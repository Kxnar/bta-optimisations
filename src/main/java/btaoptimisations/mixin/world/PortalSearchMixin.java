package btaoptimisations.mixin.world;

import btaoptimisations.world.BlockCells;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.util.helper.DyeColor;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.PortalHandler;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkPosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Going through a portal looks for one on the other side, block by block in 289 whole columns. This skips the
 * columns without any. They still get loaded, because BTA has them loaded afterwards.
 */
@Mixin(value = PortalHandler.class, remap = false)
abstract class PortalSearchMixin {
    /** The first check of each column. BTA skips it if this returns false. */
    @Redirect(
            method = "attemptToTeleportToClosestPortal",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;isAtLocation(Lnet/minecraft/core/world/pos/ChunkPosc;)Z"),
            allow = 1)
    private boolean opt$skipWithoutPortal(
            Chunk chunk,
            ChunkPosc pos,
            World world,
            Entity entity,
            DyeColor color,
            Dimension oldDimension,
            Dimension newDimension) {
        if (!chunk.isAtLocation(pos)) return false;
        if (chunk.getClass() != Chunk.class) return true;
        int portal = (newDimension.homeDim == null ? oldDimension.portalBlock : newDimension.portalBlock).id();
        for (int i = 0; i < 16; i++) {
            ChunkSection section = chunk.getSection(i);
            if (section.getClass() != ChunkSection.class) return true;
            if (section.blocks == null) continue;
            for (short block : section.blocks) if ((block & BlockCells.ID_MASK) == portal) return true;
        }
        return false;
    }
}
