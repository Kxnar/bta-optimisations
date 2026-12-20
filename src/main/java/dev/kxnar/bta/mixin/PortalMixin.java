package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Cells;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.util.helper.DyeColor;
import net.minecraft.core.world.*;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=PortalHandler.class, remap=false)
abstract class PortalMixin {
    @Unique private static final boolean opt$auditPortal = Boolean.getBoolean("btaopt.audit");
    @Unique private static final boolean opt$localPortals =
            !net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("halplibe");
    @Unique private static int opt$misses;

    // The only consumer of this branch is the first, exhaustive ID scan. Keep the
    // original existence, priority load, location and second-pass placement checks.
    @Redirect(method="attemptToTeleportToClosestPortal", at=@At(value="INVOKE",
            target="Lnet/minecraft/core/world/chunk/Chunk;isAtLocation(Lnet/minecraft/core/world/pos/ChunkPosc;)Z"), allow=1)
    private boolean opt$candidate(Chunk chunk, ChunkPosc pos, World world, Entity entity,
                                   DyeColor color, Dimension oldDim, Dimension newDim) {
        if (!chunk.isAtLocation(pos)) return false;
        if (!opt$localPortals || chunk.getClass() != Chunk.class || world.getClass() != WorldClient.class
                || chunk.world != world) return true;
        var portal = newDim.homeDim == null ? oldDim.portalBlock : newDim.portalBlock;
        if (portal != Blocks.PORTAL_NETHER && portal != Blocks.PORTAL_DRIFT) return true;
        int id = portal.id();
        if (id <= 0 || id > 0x3fff) return true;
        for (int index = 0; index < 16; index++) {
            ChunkSection section = chunk.getSection(index);
            if (section == null || section.getClass() != ChunkSection.class) return true;
            short[] cells = section.blocks;
            if (cells == null) continue;
            if (cells.length != 4096) return true;
            for (short cell : cells) if ((cell & 0x3fff) == id) return true;
        }
        if (opt$auditPortal) {
            ChunkTilePos check = new ChunkTilePos();
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 255; y >= 0; y--)
                if (chunk.getBlockId(check.set(x,y,z)) == id) throw new AssertionError("missed portal");
            if (++opt$misses == 64) System.out.println("AUDIT negative portal chunks=64");
        }
        return false;
    }

    @Redirect(method="attemptToTeleportToClosestPortal", at=@At(value="INVOKE",
            target="Lnet/minecraft/core/world/chunk/Chunk;getBlockId(Lnet/minecraft/core/world/pos/ChunkTilePosc;)I"), require=2, allow=2)
    private int opt$scan(Chunk chunk, ChunkTilePosc pos) {
        return Cells.block(chunk, pos);
    }
}
