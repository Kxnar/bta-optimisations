package btaoptimisations.mixin.entity;

import btaoptimisations.startup.Audit;
import btaoptimisations.world.BlockCells;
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

/**
 * Monsters look for their way in a copy of the world, a {@code ChunkCache}. BTA looks up the column for each
 * block. We remember the last one, which cannot change while the copy is in use.
 */
@Mixin(value = PathFinder.class, remap = false)
abstract class PathfindingMixin {
    @Unique
    private final TilePos opt$position = new TilePos();

    @Unique
    private Chunk opt$last;

    @Redirect(
            method = "isFree",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/WorldSource;getBlockId(III)I"),
            allow = 1)
    private int opt$id(WorldSource source, int x, int y, int z) {
        if (source.getClass() != ChunkCache.class || y < 0 || y >= 256 || y >= source.getHeightBlocks())
            return source.getBlockId(x, y, z);
        int chunkX = x >> 4, chunkZ = z >> 4;
        if (opt$last == null || (opt$position.x >> 4) != chunkX || (opt$position.z >> 4) != chunkZ) {
            var cache = (ChunkCache) source;
            if (!cache.isChunkLoaded(chunkX, chunkZ)) return source.getBlockId(x, y, z);
            opt$last = cache.getChunk(opt$position.set(x, y, z));
        }
        if (opt$last.getClass() != Chunk.class) return source.getBlockId(x, y, z);
        ChunkSection section = opt$last.getSection(y >> 4);
        if (section.getClass() != ChunkSection.class) return source.getBlockId(x, y, z);
        int id = Blocks.getBlock(BlockCells.id(section.blocks, BlockCells.index(x, y, z)))
                .id();
        if (Audit.ON) Audit.check("blocks on paths", source.getBlockId(x, y, z) == id);
        return id;
    }
}
