package dev.kxnar.bta.mixin;

import java.util.Collection;
import java.util.List;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.render.block.model.*;
import net.minecraft.client.render.terrain.*;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.TilePos;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value=ChunkRendererMultiDraw.class, remap=false)
abstract class AirMixin extends ChunkRenderer {
    @Shadow @Final private TilePos min;
    @Shadow @Final private TilePos max;
    @Shadow @Final private TerrainRendererMultiDraw terrainRenderer;

    private AirMixin(World w, List<TileEntity> tiles, int x, int y, int z, int size) {
        super(w, tiles, x, y, z, size);
    }

    @Redirect(method="rebuild", at=@At(value="INVOKE",
            target="Lnet/minecraft/core/world/chunk/ChunkCache;allLoaded()Z"), allow=1)
    private boolean opt$check(ChunkCache cache) {
        if (!cache.allLoaded()) return false;
        if (((Object)this).getClass() != ChunkRendererMultiDraw.class || terrainRenderer.getClass() != TerrainRendererMultiDraw.class
                || getWorld().getClass() != WorldClient.class || !renderableBlockEntities.isEmpty()
                || ((min.x | min.y | min.z) & 15) != 0 || min.y < 0 || min.y > 240
                || !size.equals(16, 16, 16)) return true;
        Chunk chunk = cache.getChunk(min);
        if (chunk.getClass() != Chunk.class) return true;
        ChunkSection section = chunk.getSection(min.y >> 4);
        if (section.getClass() != ChunkSection.class || section.blocks != null
                || Blocks.getBlock(0) != Blocks.AIR || Blocks.AIR.isEntityTile()) return true;
        BlockModel<?> model = BlockModelDispatcher.getInstance().getDispatch(Blocks.AIR);
        if (model != null && model.getClass() == BlockModelEmpty.class && model.renderLayer() == 0) {
            // One identical no-op cell leaves all tessellator state intact. Stock still deletes
            // old geometry, submits the empty pass, updates tiles and decides success.
            max.set(min).add(1, 1, 1);
        }
        return true;
    }

    @Inject(method="rebuild", at=@At("RETURN"), require=3, allow=3)
    private void opt$restore(boolean priority, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ()) max.set(min).add(size);
    }

    @Redirect(method="rebuild", at=@At(value="INVOKE",
            target="Ljava/util/List;removeAll(Ljava/util/Collection;)Z"), allow=1)
    private boolean opt$remove(List<?> tiles, Collection<?> removed) {
        if (removed.isEmpty() && tiles.getClass() == ObjectArrayList.class) return false;
        return tiles.removeAll(removed);
    }
}
