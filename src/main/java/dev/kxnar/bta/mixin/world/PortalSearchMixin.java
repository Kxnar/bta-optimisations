package dev.kxnar.bta.mixin.world;

import com.llamalad7.mixinextras.sugar.Local;
import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.BlockCursor;
import dev.kxnar.bta.world.PortalRange;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.util.helper.DyeColor;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.PortalHandler;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkPosc;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = PortalHandler.class, remap = false)
abstract class PortalSearchMixin {
    @Unique
    private static final boolean opt$auditPortal = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static final boolean opt$localPortals = !FabricLoader.getInstance().isModLoaded("halplibe");

    @Unique
    private static int opt$misses, opt$far;

    // The only consumer of this branch is the first, exhaustive ID scan. Keep the
    // original existence, priority load, location and second-pass placement checks.
    @Redirect(
            method = "attemptToTeleportToClosestPortal",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;isAtLocation(Lnet/minecraft/core/world/pos/ChunkPosc;)Z"),
            allow = 1)
    private boolean opt$candidate(
            Chunk chunk,
            ChunkPosc pos,
            World world,
            Entity entity,
            DyeColor color,
            Dimension oldDim,
            Dimension newDim,
            @Local(index = 7) double best) {
        if (!chunk.isAtLocation(pos)) return false;
        if (!opt$localPortals
                || chunk.getClass() != Chunk.class
                || world.getClass() != WorldClient.class
                || chunk.world != world) return true;
        var portal = newDim.homeDim == null ? oldDim.portalBlock : newDim.portalBlock;
        if (portal != Blocks.PORTAL_NETHER && portal != Blocks.PORTAL_DRIFT) return true;
        int id = portal.id();
        if (id <= 0 || id > BlockCells.ID_MASK) return true;
        // Keep every priority load. Skip only a pure ID scan, after an earlier
        // winner, when even the nearest point cannot win Java's strict tie.
        if (color == null && PortalRange.outside(pos.x(), pos.z(), entity.x, entity.z, best)) {
            if (opt$auditPortal) {
                for (int x = 0; x < 16; x++)
                    for (int z = 0; z < 16; z++) {
                        double dx = (pos.x() * 16 + x) + 0.5 - entity.x, dz = (pos.z() * 16 + z) + 0.5 - entity.z;
                        if (dx * dx + dz * dz < best) throw new AssertionError("bad portal bound");
                    }
                if (++opt$far == 32) System.out.println("AUDIT distant portal chunks=32");
            }
            return false;
        }
        for (int index = 0; index < 16; index++) {
            ChunkSection section = chunk.getSection(index);
            if (section == null || section.getClass() != ChunkSection.class) return true;
            short[] cells = section.blocks;
            if (cells == null) continue;
            if (cells.length != 4096) return true;
            for (short cell : cells) if ((cell & BlockCells.ID_MASK) == id) return true;
        }
        if (opt$auditPortal) {
            ChunkTilePos check = new ChunkTilePos();
            for (int x = 0; x < 16; x++)
                for (int z = 0; z < 16; z++)
                    for (int y = 255; y >= 0; y--)
                        if (chunk.getBlockId(check.set(x, y, z)) == id) throw new AssertionError("missed portal");
            if (++opt$misses == 64) System.out.println("AUDIT negative portal chunks=64");
        }
        return false;
    }

    @Redirect(
            method = "attemptToTeleportToClosestPortal",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;getBlockId(Lnet/minecraft/core/world/pos/ChunkTilePosc;)I"),
            require = 2,
            allow = 2)
    private int opt$scan(Chunk chunk, ChunkTilePosc pos) {
        return BlockCursor.block(chunk, pos);
    }
}
