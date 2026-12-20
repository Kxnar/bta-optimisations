package dev.kxnar.bta.mixin;

import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.WorldEmpty;
import net.minecraft.client.world.chunk.provider.ChunkProviderViewer;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.Mixin;

/**
 * WorldEmpty's constructor runs the full spawn search against two preview chunks.
 * Keep its millions of queries out of the live world's type profiles. The pinned
 * viewer never retains its argument, so HotSpot can eliminate both local keys.
 */
@Mixin(value=WorldEmpty.class,remap=false)
abstract class ViewerMixin extends WorldClient {
    private ViewerMixin(WorldClient parent, Dimension dimension) { super(parent,dimension); }

    @Override public Block<?> getBlockType(TilePosc pos) {
        if (!findingSpawnPoint || pos.getClass()!=TilePos.class
                || !(getChunkProvider() instanceof ChunkProviderViewer viewer)) return super.getBlockType(pos);
        if (!pos.inBounds(this)) return Blocks.AIR;
        // The display chunk may contain a live preview block at the origin.
        return viewer.provideChunk(new ChunkPos(pos),true).getBlock(new ChunkTilePos(pos));
    }

    @Override public int getBlockId(int x,int y,int z) {
        return getBlockType(new TilePos(x,y,z)).id();
    }
}
