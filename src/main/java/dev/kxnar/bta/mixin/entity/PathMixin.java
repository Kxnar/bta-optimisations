package dev.kxnar.bta.mixin.entity;

import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pathfinder.PathFinder;
import net.minecraft.core.world.pos.TilePos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** A PathFinder holds a single final WorldSource. The pinned cache fixes its column references at construction. */
@Mixin(value = PathFinder.class, remap = false)
abstract class PathMixin {
    @Unique
    private final TilePos opt$position = new TilePos();

    @Unique
    private Chunk opt$last;

    @Unique
    private static final boolean opt$auditPath = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$pathCells;

    @Redirect(
            method = "isFree",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/WorldSource;getBlockId(III)I"),
            allow = 1)
    private int opt$id(WorldSource source, int x, int y, int z) {
        if (source.getClass() != ChunkCache.class || y < 0 || y >= 256 || y >= source.getHeightBlocks())
            return source.getBlockId(x, y, z);
        int cx = x >> 4, cz = z >> 4;
        if (opt$last == null || (opt$position.x >> 4) != cx || (opt$position.z >> 4) != cz) {
            var cache = (ChunkCache) source;
            if (!cache.isChunkLoaded(cx, cz)) return source.getBlockId(x, y, z);
            opt$last = cache.getChunk(opt$position.set(x, y, z));
        }
        if (opt$last.getClass() != Chunk.class) return source.getBlockId(x, y, z);
        ChunkSection part = opt$last.getSection(y >> 4);
        if (part.getClass() != ChunkSection.class) return source.getBlockId(x, y, z);
        int value = Blocks.getBlock(
                        part.blocks == null ? 0 : part.blocks[(y & 15) << 8 | (z & 15) << 4 | (x & 15)] & 0x3fff)
                .id();
        if (opt$auditPath) {
            if (source.getBlockId(x, y, z) != value) throw new AssertionError("path cell mismatch");
            if (++opt$pathCells == 10000) System.out.println("AUDIT path cells=10000");
        }
        return value;
    }
}
