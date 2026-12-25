package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.MeshPacket;
import btaoptimisations.mesh.MeshPacketTarget;
import btaoptimisations.mesh.MeshScheduler;
import btaoptimisations.mesh.SectionGrid;
import btaoptimisations.mesh.SectionMesh;
import btaoptimisations.startup.RendererChoice;
import btaoptimisations.world.ChunkStreamer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import net.minecraft.client.render.TileEntityRenderDispatcher;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import net.minecraft.client.render.terrain.VertexBuffer;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** One section of BTA's grid. Shows the mesh that {@link MeshScheduler} has built for it. */
@Mixin(value = ChunkRendererMultiDraw.class, remap = false)
abstract class SectionRendererMixin extends ChunkRenderer implements SectionGrid.SectionRenderer {
    /** The bits of both passes, solid and translucent. */
    @Unique
    private static final int opt$ALL_PASSES = 0b11;

    @Shadow
    @Final
    private TerrainRendererMultiDraw terrainRenderer;

    @Shadow
    @Final
    public VertexBuffer.Entry<TessellatorTerrainImpl.TerrainVertexConfig>[] renderListEntries;

    private SectionRendererMixin(World world, List<TileEntity> tiles, int x, int y, int z, int size) {
        super(world, tiles, x, y, z, size);
    }

    @Redirect(
            method = "reset",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/terrain/TerrainRendererMultiDraw;chunkDeleted(Lnet/minecraft/client/render/terrain/ChunkRendererMultiDraw;)V"),
            allow = 1)
    private void opt$resetDelete(TerrainRendererMultiDraw tr, ChunkRendererMultiDraw self) {
        if (!RendererChoice.VULKAN) tr.chunkDeleted(self);
    }

    @Override
    public TilePosc btaopt$position() {
        return pos;
    }

    @SuppressWarnings("unchecked")
    @Unique
    private void opt$draw(int pass, MeshPacket packet) {
        if (packet == null) return;
        // One bit for each pass, set while the section has nothing to draw in it. This clears the bit of this pass.
        emptyBitSet &= ~(1 << pass);
        // With Vulkan, TerrainRenderer draws it.
        if (RendererChoice.VULKAN) return;
        var list = terrainRenderer.getOrCreateRenderList((ChunkRendererMultiDraw) (Object) this, pass);
        renderListEntries[pass] = (VertexBuffer.Entry<TessellatorTerrainImpl.TerrainVertexConfig>)
                ((MeshPacketTarget) list).btaopt$add(packet, visible);
    }

    /** What BTA does at the end of {@code ChunkRendererMultiDraw.rebuild}. */
    @Override
    public void btaopt$show(SectionMesh mesh, ChunkStreamer provider) {
        if (!RendererChoice.VULKAN) terrainRenderer.chunkDeleted((ChunkRendererMultiDraw) (Object) this);
        ++updates;
        emptyBitSet = opt$ALL_PASSES;
        opt$draw(0, mesh.solid);
        opt$draw(1, mesh.translucent);
        if (mesh.tiles != null || !renderableBlockEntities.isEmpty()) opt$showBlockEntities(mesh.tiles, provider);
        compiled = true;
    }

    @Override
    public void btaopt$reveal(boolean seen) {
        if (visible == seen) return;
        visible = seen;
        if (!RendererChoice.VULKAN) terrainRenderer.chunkVisibilityChanged((ChunkRendererMultiDraw) (Object) this);
    }

    /** Block entities that draw themselves, such as chests. The renderer has a list of those of all sections. */
    @Unique
    private void opt$showBlockEntities(short[] cells, ChunkStreamer provider) {
        var found = new ArrayList<TileEntity>();
        if (cells != null) {
            var chunk = provider != null ? provider.peek(pos.x >> 4, pos.z >> 4) : null;
            if (chunk == null) chunk = getWorld().getChunk(new ChunkPos(pos.x >> 4, pos.z >> 4), false);
            var position = new ChunkTilePos();
            for (short cell : cells) {
                // Takes the numbers apart that BlockCells.index has put together: yyyyzzzzxxxx.
                position.set(cell & 15, pos.y + (cell >> 8), cell >> 4 & 15);
                TileEntity tile = chunk.getTileEntity(position);
                if (tile != null && TileEntityRenderDispatcher.instance.hasRenderer(tile)) found.add(tile);
            }
        }
        if (found.equals(renderableBlockEntities)) return;
        var gone = new HashSet<>(renderableBlockEntities);
        renderableBlockEntities.clear();
        renderableBlockEntities.addAll(found);
        for (TileEntity tile : found) if (!gone.remove(tile)) globalRenderableBlockEntities.add(tile);
        if (!gone.isEmpty()) globalRenderableBlockEntities.removeAll(gone);
    }
}
