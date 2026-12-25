package dev.kxnar.bta.mixin.mesh;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.CompiledModelView;
import dev.kxnar.bta.mesh.CubeModels;
import dev.kxnar.bta.mesh.SectionQuadBuilder;
import dev.kxnar.bta.world.BlockCells;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.util.helper.Direction;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.useless.dragonfly.models.block.StaticBlockModel;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

@Mixin(value = BlockModelGeneric.class, remap = false)
abstract class BuriedMixin {
    @Shadow
    public boolean forceCullSelf;

    @Unique
    private static final boolean opt$checkHidden = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$hidden;

    @WrapMethod(method = "cullSide")
    private boolean opt$cullSide(WorldSource world, TilePosc pos, Direction dir, Operation<Boolean> original) {
        SectionQuadBuilder builder = SectionQuadBuilder.current();
        if (builder != null) {
            Block<?> b = ((BlockModelGeneric<?>) (Object) this).block;
            int selfId = b != null && b.getClass() == Block.class ? b.id() : -1;
            if (!forceCullSelf || selfId >= 0) {
                int r = builder.cullSide(world, pos, dir, forceCullSelf, selfId);
                if (r >= 0) {
                    boolean res = r != 0;
                    if (opt$checkHidden) {
                        TilePos q = pos.add(dir, new TilePos());
                        boolean expected = (forceCullSelf && world.getBlockType(q) == b) || world.isBlockOpaqueCube(q);
                        if (res != expected) throw new AssertionError("mixed cullSide");
                    }
                    return res;
                }
            }
        }
        return original.call(world, pos, dir);
    }

    // Rendering is already in BTA's live loop, after model resolution, metadata,
    // pass selection and any tile callback. Reject only faces whose six possible
    // adjacent samples are the exact same opaque block in this section.
    @Unique
    private static boolean opt$buried(
            BlockModelGeneric<?> source, StaticBlockModel model, WorldSource world, TilePosc pos) {
        if (source.getClass() != BlockModelGeneric.class
                || model.getClass() != StaticBlockModelMojang.class
                || world.getClass() != ChunkCache.class
                || pos.getClass() != TilePos.class) return false;
        int x = pos.x() & 15, y = pos.y() & 15, z = pos.z() & 15;
        if (x == 0
                || x == 15
                || y == 0
                || y == 15
                || z == 0
                || z == 15
                || pos.y() < 0
                || pos.y() + 1 >= world.getHeightBlocks()) return false;
        ChunkCache cache = (ChunkCache) world;
        if (!cache.isChunkLoaded(pos)) return false;
        Chunk chunk = cache.getChunk(pos);
        if (chunk.getClass() != Chunk.class) return false;
        ChunkSection section = chunk.getSection(pos.y() >> 4);
        if (section.getClass() != ChunkSection.class || section.blocks == null || section.blocks.length != 4096)
            return false;
        short[] ids = section.blocks;
        int i = (y << 8) | (z << 4) | x;
        int current = ids[i] & BlockCells.ID_MASK;
        if (current == 0) return false;
        Block<?> block = source.block;
        if (block.getClass() != Block.class
                || Blocks.getBlock(current) != block
                || !(model instanceof CompiledModelView view)
                || !view.btaopt$cullable()) return false;
        boolean same = (((ids[i - 1] ^ current)
                                | (ids[i + 1] ^ current)
                                | (ids[i - 16] ^ current)
                                | (ids[i + 16] ^ current)
                                | (ids[i - 256] ^ current)
                                | (ids[i + 256] ^ current))
                        & BlockCells.ID_MASK)
                == 0;
        if (same) return source.forceCullSelf || CubeModels.opaque(block);
        CubeModels.Cache c = CubeModels.cache();
        c.ready(CubeModels.epoch());
        return c.isOpaque(ids[i - 1] & BlockCells.ID_MASK)
                && c.isOpaque(ids[i + 1] & BlockCells.ID_MASK)
                && c.isOpaque(ids[i - 16] & BlockCells.ID_MASK)
                && c.isOpaque(ids[i + 16] & BlockCells.ID_MASK)
                && c.isOpaque(ids[i - 256] & BlockCells.ID_MASK)
                && c.isOpaque(ids[i + 256] & BlockCells.ID_MASK);
    }

    @Redirect(
            method = "renderAttached",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lorg/useless/dragonfly/models/block/StaticBlockModel;renderAttached(Lnet/minecraft/client/render/block/model/generic/BlockModelGeneric;Lnet/minecraft/client/render/tessellator/TessellatorGeneral;Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;IIIDDDZZLnet/minecraft/client/render/texture/stitcher/IconCoordinate;)Z"),
            allow = 1)
    private boolean opt$draw(
            StaticBlockModel model,
            BlockModelGeneric<?> source,
            TessellatorGeneral out,
            WorldSource world,
            TilePosc pos,
            int rx,
            int ry,
            int rz,
            double x,
            double y,
            double z,
            boolean lock,
            boolean cull,
            IconCoordinate override) {
        if (cull && (rx | ry | rz) == 0 && opt$buried(source, model, world, pos)) {
            if (opt$checkHidden) {
                if (model.renderAttached(source, out, world, pos, rx, ry, rz, x, y, z, lock, true, override))
                    throw new AssertionError("hidden model emitted a face");
                if (++opt$hidden == 1000) System.out.println("AUDIT buried cubes=1000");
            }
            return false;
        }
        return model.renderAttached(source, out, world, pos, rx, ry, rz, x, y, z, lock, cull, override);
    }
}
