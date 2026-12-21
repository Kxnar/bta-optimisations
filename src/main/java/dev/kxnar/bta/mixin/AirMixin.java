package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.SectionJob;
import dev.kxnar.bta.mesh.MeshBatch;
import dev.kxnar.bta.mesh.MixedEmitter;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.world.WorldSource;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.Collection;
import java.util.Arrays;
import dev.kxnar.bta.ModelLookup;
import net.minecraft.core.block.Block;
import net.minecraft.core.world.pos.TilePosc;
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
abstract class AirMixin extends ChunkRenderer implements MeshBatch.Candidate, MixedEmitter.Host {
    @Unique private static final boolean opt$resident=dev.kxnar.bta.mesh.Backend.FAST_SCENE;
    public int btaopt$visibility(dev.kxnar.bta.ViewState view) {
        return !size.equals(16,16,16) ? -1 : view.outside(pos.x,pos.y,pos.z) ? 0 : 1;
    }

    public boolean btaopt$forecastNeighbourhood() {
        return getWorld().getChunkProvider() instanceof dev.kxnar.bta.StreamProvider provider
                && provider.anticipate(pos.x>>4,pos.z>>4);
    }

    public boolean btaopt$buildClear() {
        if (compiled || emptyBitSet!=3 || !renderableBlockEntities.isEmpty()
                || ((pos.x|pos.y|pos.z)&15)!=0 || pos.y<0 || pos.y>240 || !size.equals(16,16,16)
                || terrainRenderer.getClass()!=TerrainRendererMultiDraw.class || getWorld().getClass()!=WorldClient.class
                || !(getWorld().getChunkProvider() instanceof dev.kxnar.bta.StreamProvider stream)
                || !stream.owns()) return false;
        Chunk c=stream.loadedForMesh(pos.x>>4,pos.z>>4);
        if (c==null || c.getClass()!=Chunk.class || !c.isTerrainPopulated) return false;
        ChunkSection section=c.getSection(pos.y>>4);
        if (section.getClass()!=ChunkSection.class || section.blocks!=null && !Arrays.equals(section.blocks,opt$zeros)
                || Blocks.getBlock(0)!=Blocks.AIR || Blocks.AIR.isEntityTile()) return false;
        var model=BlockModelDispatcher.getInstance().getDispatch(Blocks.AIR);
        return model!=null && model.getClass()==BlockModelEmpty.class && model.renderLayer()==0
                && stream.rebuildClear(this,pos);
    }

    public SectionJob btaopt$snapshot() {
        if (!opt$resident || terrainRenderer.getClass()!=TerrainRendererMultiDraw.class
                || getWorld().getClass()!=WorldClient.class || !renderableBlockEntities.isEmpty()
                || ((pos.x|pos.y|pos.z)&15)!=0 || !size.equals(16,16,16)) return null;
        return SectionJob.speculate(getWorld(),pos,opt$reuse);
    }

    @Unique private static final short[] opt$zeros = new short[4096];
    @Unique private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");
    @Unique private ChunkSection opt$center;
    @Unique private SectionJob opt$job;
    @Unique private MixedEmitter opt$mixed;
    @Unique private long opt$reuse;
    @Shadow @Final private static TessellatorTerrainImpl TESSELLATOR;
    @Shadow protected abstract boolean renderBlock(WorldSource source, BlockModel<?> model, TilePos pos);
    public boolean btaopt$renderBlock(WorldSource source, BlockModel<?> model, TilePos pos) {
        return renderBlock(source, model, pos);
    }

    @Inject(method="reset", at=@At("HEAD"), allow=1)
    private void opt$invalidate(CallbackInfo ci) { opt$reuse++; if (opt$resident) MeshBatch.owner().cancel(this); }
    @Shadow @Final private TilePos min;
    @Shadow @Final private TilePos max;
    @Shadow @Final private TerrainRendererMultiDraw terrainRenderer;

    private AirMixin(World w, List<TileEntity> tiles, int x, int y, int z, int size) {
        super(w, tiles, x, y, z, size);
    }

    @Redirect(method="rebuild", at=@At(value="INVOKE",
            target="Lnet/minecraft/core/world/chunk/ChunkCache;allLoaded()Z"), allow=1)
    private boolean opt$check(ChunkCache cache) {
        opt$center = null;
        if (!cache.allLoaded()) return false;
        if (((Object)this).getClass() != ChunkRendererMultiDraw.class || terrainRenderer.getClass() != TerrainRendererMultiDraw.class
                || getWorld().getClass() != WorldClient.class
                || ((min.x | min.y | min.z) & 15) != 0 || min.y < 0 || min.y > 240
                || !size.equals(16, 16, 16)) return true;
        Chunk chunk = cache.getChunk(min);
        if (chunk.getClass() != Chunk.class) return true;
        ChunkSection section = chunk.getSection(min.y >> 4);
        if (section.getClass() != ChunkSection.class) return true;
        opt$center = section;
        if (!renderableBlockEntities.isEmpty()) return true;
        if (section.blocks != null && !Arrays.equals(section.blocks, opt$zeros)) {
            if (SectionJob.ENABLED && cache.getClass() == ChunkCache.class) {
                int capacity=TESSELLATOR.data.getBuffer().capacity();
                SectionJob ready=opt$resident ? MeshBatch.owner().take(this,cache,capacity) : null;
                if (ready==null && !(opt$resident && MeshBatch.owner().rejected(this)))
                    ready = SectionJob.prepare(getWorld(), cache, min, opt$reuse, capacity);
                if (ready != null && ready.valid(getWorld(), pos, opt$reuse)) {
                    opt$job = ready;
                    max.set(min).add(1, 1, 1);
                    return true;
                }
            }
            if (opt$resident && dev.kxnar.bta.mesh.Backend.activeScene() && cache.getClass() == ChunkCache.class) {
                MixedEmitter emitter = MixedEmitter.owner();
                if (emitter.begin(cache, min, section)) {
                    opt$mixed = emitter;
                    if (emitter.isWholePass0()) max.set(min).add(1, 1, 1);
                }
            }
            return true;
        }
        if (Blocks.getBlock(0) != Blocks.AIR || Blocks.AIR.isEntityTile()) return true;
        BlockModel<?> model = BlockModelDispatcher.getInstance().getDispatch(Blocks.AIR);
        if (model != null && model.getClass() == BlockModelEmpty.class && model.renderLayer() == 0) {
            // One identical no-op cell leaves all tessellator state intact. Stock still deletes
            // old geometry, submits the empty pass, updates tiles and decides success.
            max.set(min).add(1, 1, 1);
        }
        return true;
    }

    // The outer renderer loop visits exactly one aligned section. Keep neighbours,
    // tile entities and all model queries on their ordinary, live ChunkCache.
    @Redirect(method="rebuild", at=@At(value="INVOKE", target=
        "Lnet/minecraft/core/world/chunk/ChunkCache;getBlockType(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/block/Block;"), allow=1)
    private Block<?> opt$cell(ChunkCache cache, TilePosc pos) {
        if (opt$center == null) return cache.getBlockType(pos);
        short[] cells = opt$center.blocks;
        int id = cells == null ? 0 : cells[(pos.y() & 15) << 8 | (pos.z() & 15) << 4 | pos.x() & 15] & 0x3fff;
        Block<?> cell = Blocks.getBlock(id);
        if (opt$audit && cell != cache.getBlockType(pos)) throw new AssertionError("center lookup");
        return cell;
    }

    @Redirect(method="rebuild", at=@At(value="INVOKE", target=
        "Lnet/minecraft/client/render/block/model/BlockModelDispatcher;getDispatch(Ljava/lang/Object;)Ljava/lang/Object;"), allow=1)
    private Object opt$model(BlockModelDispatcher dispatcher, Object key) {
        Block<?> block = (Block<?>)key;
        if (block != null && (Object)dispatcher instanceof ModelLookup lookup) return lookup.btaopt$model(block);
        return dispatcher.getDispatch(block);
    }

    // The validated first cell is always layer zero. Retain Java's start/draw, old
    // geometry deletion, tile bookkeeping, success result and upload point.
    @Redirect(method="rebuild", at=@At(value="INVOKE", target=
        "Lnet/minecraft/client/render/terrain/ChunkRendererMultiDraw;renderBlock(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/client/render/block/model/BlockModel;Lnet/minecraft/core/world/pos/TilePos;)Z"), allow=1)
    private boolean opt$submit(ChunkRendererMultiDraw renderer, WorldSource source, BlockModel<?> model, TilePos cell) {
        if (opt$job != null) {
            SectionJob ready = opt$job;
            opt$job = null;
            return ready.publish(TESSELLATOR);
        }
        MixedEmitter mixed = opt$mixed;
        if (mixed != null) {
            if (mixed.isWholePass0()) return mixed.renderWholePass0(this, source, TESSELLATOR);
            int r = mixed.tryRender(model, cell, TESSELLATOR);
            if (r >= 0) return r != 0;
        } else if (opt$resident && model.getClass() == BlockModelEmpty.class) {
            return false;
        }
        return renderBlock(source, model, cell);
    }

    @Redirect(method="rebuild", at=@At(value="INVOKE", target=
        "Lnet/minecraft/client/render/terrain/TerrainRendererMultiDraw;chunkRendered(Lnet/minecraft/client/render/terrain/ChunkRendererMultiDraw;Lnet/minecraft/client/render/tessellator/TessellatorTerrainImpl;I)V"), allow=1)
    private void opt$chunkRendered(TerrainRendererMultiDraw target, ChunkRendererMultiDraw chunk,
                                   TessellatorTerrainImpl tessellator, int pass) {
        if (!dev.kxnar.bta.mesh.Backend.ENABLED) {
            target.chunkRendered(chunk, tessellator, pass);
            return;
        }
        dev.kxnar.bta.mesh.ResidentTerrain.setUploadPass(pass);
        try { target.chunkRendered(chunk, tessellator, pass); }
        finally { dev.kxnar.bta.mesh.ResidentTerrain.setUploadPass(-1); }
    }

    @Inject(method="rebuild", at=@At("RETURN"), require=3, allow=3)
    private void opt$restore(boolean priority, CallbackInfoReturnable<Boolean> cir) {
        opt$center = null;
        if (opt$mixed != null) {
            opt$mixed.end();
            opt$mixed = null;
        }
        if (cir.getReturnValueZ()) max.set(min).add(size);
    }

    @Redirect(method="rebuild", at=@At(value="INVOKE",
            target="Ljava/util/List;removeAll(Ljava/util/Collection;)Z"), allow=1)
    private boolean opt$remove(List<?> tiles, Collection<?> removed) {
        if (removed.isEmpty() && tiles.getClass() == ObjectArrayList.class) return false;
        return tiles.removeAll(removed);
    }
}
