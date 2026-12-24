package dev.kxnar.bta.mixin;

import dev.kxnar.bta.StreamProvider;
import dev.kxnar.bta.mesh.*;
import java.util.*;
import net.minecraft.client.render.TileEntityRenderDispatcher;
import net.minecraft.client.render.terrain.*;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/** Shows sections that {@link Meshes} built. */
@Mixin(value = ChunkRendererMultiDraw.class, remap = false)
abstract class SlotMixin extends ChunkRenderer implements Meshes.Slot {
    @Shadow
    @Final
    private TerrainRendererMultiDraw terrainRenderer;

    @Shadow
    @Final
    public VertexBuffer.Entry<TessellatorTerrainImpl.TerrainVertexConfig>[] renderListEntries;

    private SlotMixin(World w, List<TileEntity> tiles, int x, int y, int z, int size) {
        super(w, tiles, x, y, z, size);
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
        if (!Backend.DIRECT) tr.chunkDeleted(self);
    }

    @Override
    public TilePosc btaopt$position() {
        return pos;
    }

    @SuppressWarnings("unchecked")
    @Unique
    private void opt$draw(int pass, Packet packet) {
        if (packet == null) return;
        emptyBitSet &= ~(1 << pass);
        // Otherwise the terrain view hands it to a renderer of its own.
        if (!packet.raw) return;
        var list = terrainRenderer.getOrCreateRenderList((ChunkRendererMultiDraw) (Object) this, pass);
        renderListEntries[pass] = (VertexBuffer.Entry<TessellatorTerrainImpl.TerrainVertexConfig>)
                ((PacketList) list).btaopt$add(packet, visible);
    }

    // The visible end of ChunkRendererMultiDraw.rebuild.
    @Override
    public void btaopt$show(SectionMesh mesh, StreamProvider provider) {
        if (!Backend.DIRECT) terrainRenderer.chunkDeleted((ChunkRendererMultiDraw) (Object) this);
        ++updates;
        emptyBitSet = 3;
        opt$draw(0, mesh.solid);
        opt$draw(1, mesh.translucent);
        if (mesh.tiles != null || !renderableBlockEntities.isEmpty()) opt$tiles(mesh.tiles, provider);
        compiled = true;
    }

    @Override
    public void btaopt$reveal(boolean seen) {
        if (visible == seen) return;
        visible = seen;
        if (!Backend.DIRECT) terrainRenderer.chunkVisibilityChanged((ChunkRendererMultiDraw) (Object) this);
    }

    @Unique
    private static void opt$removeGlobal(List<TileEntity> global, TileEntity target) {
        int last = global.size() - 1;
        for (int i = last; i >= 0; i--)
            if (global.get(i) == target) {
                if (i != last) global.set(i, global.get(last));
                global.remove(last);
                return;
            }
    }

    @Unique
    private void opt$tiles(short[] cells, StreamProvider provider) {
        if (cells == null) {
            for (int i = 0, n = renderableBlockEntities.size(); i < n; i++)
                opt$removeGlobal(globalRenderableBlockEntities, renderableBlockEntities.get(i));
            renderableBlockEntities.clear();
            return;
        }
        var chunk = provider != null ? provider.resident(pos.x >> 4, pos.z >> 4) : null;
        if (chunk == null) chunk = getWorld().getChunk(new ChunkPos(pos.x >> 4, pos.z >> 4), false);
        var at = new ChunkTilePos();
        int prevSize = renderableBlockEntities.size();
        if (prevSize > 0 && cells.length == prevSize) {
            boolean same = true;
            for (int i = 0; i < prevSize; i++) {
                short cell = cells[i];
                at.set(cell & 15, pos.y + (cell >> 8), cell >> 4 & 15);
                TileEntity tile = chunk.getTileEntity(at);
                if (tile != renderableBlockEntities.get(i) || !TileEntityRenderDispatcher.instance.hasRenderer(tile)) {
                    same = false;
                    break;
                }
            }
            if (same) return;
        }
        var before = prevSize == 0 ? null : new HashSet<>(renderableBlockEntities);
        renderableBlockEntities.clear();
        for (short cell : cells) {
            at.set(cell & 15, pos.y + (cell >> 8), cell >> 4 & 15);
            TileEntity tile = chunk.getTileEntity(at);
            if (tile != null && TileEntityRenderDispatcher.instance.hasRenderer(tile))
                renderableBlockEntities.add(tile);
        }
        for (int i = 0, n = renderableBlockEntities.size(); i < n; i++) {
            TileEntity tile = renderableBlockEntities.get(i);
            if (before == null || !before.remove(tile)) globalRenderableBlockEntities.add(tile);
        }
        if (before != null && !before.isEmpty()) {
            if (before.size() <= 4)
                for (TileEntity tile : before) opt$removeGlobal(globalRenderableBlockEntities, tile);
            else globalRenderableBlockEntities.removeAll(before);
        }
    }
}
