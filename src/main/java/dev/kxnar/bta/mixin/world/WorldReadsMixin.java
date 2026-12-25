package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.BlockCursor;
import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.world.RandomTickBands;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = World.class, remap = false)
abstract class WorldReadsMixin {
    @Unique
    private static final boolean opt$auditBands = Boolean.getBoolean("btaopt.audit");

    @Unique
    private int opt$bandChecks;

    @Redirect(
            method = "updateEntityWithOptionalForce",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;areBlocksLoaded(IIIIII)Z"),
            allow = 1)
    private boolean opt$surrounded(World world, int x, int y, int z, int x1, int y1, int z1) {
        if (world.getClass() == WorldClient.class
                && world.getChunkProvider() instanceof ChunkStreamer n
                && (x1 >> 4) - (x >> 4) == 4
                && (z1 >> 4) - (z >> 4) == 4) return n.areColumnsLoaded(x >> 4, z >> 4, x1 >> 4, z1 >> 4);
        return world.areBlocksLoaded(x, y, z, x1, y1, z1);
    }

    @Redirect(
            method = "updateBlocksAndPlayCaveSounds",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;getBlockId(Lnet/minecraft/core/world/pos/ChunkTilePosc;)I"),
            allow = 1)
    private int opt$tick(Chunk chunk, ChunkTilePosc pos) {
        if (chunk instanceof RandomTickBands mask
                && (mask.btaopt$bands() & 1L << (pos.y() >> 2)) == 0
                && !Blocks.shouldTick[0]) {
            if (opt$auditBands) {
                int actual = chunk.getBlockId(pos);
                if (Blocks.shouldTick[actual]) throw new AssertionError("tick band false negative");
                if (++opt$bandChecks == 10000) System.out.println("AUDIT tick band skips=10000");
            }
            return 0;
        }
        return BlockCursor.block(chunk, pos);
    }

    @Redirect(
            method = "getSavedLightValue",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/Chunk;getLightLevel(Lnet/minecraft/core/enums/LightLayer;Lnet/minecraft/core/world/pos/ChunkTilePosc;)I"),
            allow = 1)
    private int opt$light(Chunk chunk, LightLayer layer, ChunkTilePosc pos) {
        if (chunk.getClass() != Chunk.class || pos.getClass() != ChunkTilePos.class || layer == null)
            return chunk.getLightLevel(layer, pos);
        if (!pos.inBounds()) return 0;
        var section = chunk.getSection(pos.y() >> 4);
        if (section.getClass() != ChunkSection.class) return chunk.getLightLevel(layer, pos);
        byte[] cells = section.lightData;
        if (cells == null) return 0;
        byte b = cells[(pos.y() & 15) << 8 | pos.z() << 4 | pos.x()];
        return layer == LightLayer.Sky
                ? LightIndexHelper.skyLightFromIndex(b)
                : LightIndexHelper.blockLightFromIndex(b);
    }
}
