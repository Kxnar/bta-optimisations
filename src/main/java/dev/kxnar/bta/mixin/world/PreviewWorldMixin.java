package dev.kxnar.bta.mixin.world;

import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.WorldEmpty;
import net.minecraft.client.world.chunk.provider.ChunkProviderViewer;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.chunk.DisplayChunk;
import net.minecraft.core.world.chunk.EmptyChunk;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import net.minecraft.core.world.type.WorldTypes;
import org.spongepowered.asm.mixin.Mixin;

/**
 * WorldEmpty's constructor runs a 10,000x256 spawn search against two all-air preview
 * chunks using a local Random. When DisplayChunk has no preview block, every cell is
 * AIR so the loop always exhausts all 10,000 attempts and sets (0, height(0,0)-1, 0).
 */
@Mixin(value = WorldEmpty.class, remap = false)
abstract class PreviewWorldMixin extends WorldClient {
    private PreviewWorldMixin(WorldClient parent, Dimension dimension) {
        super(parent, dimension);
    }

    @Override
    protected void getInitialSpawnLocation(Biome startingBiome) {
        var type = getWorldType();
        if (startingBiome == null
                && DisplayChunk.displayBlockId == 0
                && getChunkProvider() instanceof ChunkProviderViewer viewer
                && viewer.displayChunk.getClass() == DisplayChunk.class
                && viewer.blankChunk.getClass() == EmptyChunk.class
                && (type == WorldTypes.OVERWORLD_DEFAULT || type == WorldTypes.OVERWORLD_EXTENDED)) {
            getLevelData().getSpawnPos().set(0, getHeightValue(0, 0) - 1, 0);
            return;
        }
        super.getInitialSpawnLocation(startingBiome);
    }

    @Override
    public Block<?> getBlockType(TilePosc pos) {
        if (!findingSpawnPoint
                || pos.getClass() != TilePos.class
                || !(getChunkProvider() instanceof ChunkProviderViewer viewer)) return super.getBlockType(pos);
        if (!pos.inBounds(this)) return Blocks.AIR;
        // The display chunk may contain a live preview block at the origin.
        return viewer.provideChunk(new ChunkPos(pos), true).getBlock(new ChunkTilePos(pos));
    }

    @Override
    public int getBlockId(int x, int y, int z) {
        return getBlockType(new TilePos(x, y, z)).id();
    }
}
