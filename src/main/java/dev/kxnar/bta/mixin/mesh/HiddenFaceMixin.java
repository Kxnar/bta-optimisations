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

/**
 * Leaves out faces that a neighbour hides, faster than BTA: from the arrays of the {@link SectionQuadBuilder}, or
 * for all six faces of a block at once.
 */
@Mixin(value = BlockModelGeneric.class, remap = false)
abstract class HiddenFaceMixin {
    @Shadow
    public boolean forceCullSelf;

    @Unique
    private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$hiddenBlocks;

    @WrapMethod(method = "cullSide")
    private boolean opt$cullSide(WorldSource world, TilePosc pos, Direction dir, Operation<Boolean> original) {
        SectionQuadBuilder builder = SectionQuadBuilder.current();
        if (builder != null) {
            Block<?> block = ((BlockModelGeneric<?>) (Object) this).block;
            int id = block != null && block.getClass() == Block.class ? block.id() : -1;
            if (!forceCullSelf || id >= 0) {
                int culled = builder.cullSide(world, pos, dir, forceCullSelf, id);
                if (culled >= 0) {
                    boolean hidden = culled != 0;
                    if (opt$audit) {
                        TilePos next = pos.add(dir, new TilePos());
                        boolean expected =
                                (forceCullSelf && world.getBlockType(next) == block) || world.isBlockOpaqueCube(next);
                        if (hidden != expected) throw new AssertionError("mixed cullSide");
                    }
                    return hidden;
                }
            }
        }
        return original.call(world, pos, dir);
    }

    /** The steps to the six neighbours in the arrays of a section. */
    @Unique
    private static final int[] opt$neighbours = {-1, 1, -16, 16, -256, 256};

    /** Whether no face of this block can be seen, if that can be told from its own section. */
    @Unique
    private static boolean opt$isHidden(
            BlockModelGeneric<?> source, StaticBlockModel model, WorldSource world, TilePosc pos) {
        if (source.getClass() != BlockModelGeneric.class
                || model.getClass() != StaticBlockModelMojang.class
                || world.getClass() != ChunkCache.class
                || pos.getClass() != TilePos.class
                || source.block.getClass() != Block.class
                || pos.y() < 0
                || pos.y() + 1 >= world.getHeightBlocks()) return false;
        int x = pos.x() & 15, y = pos.y() & 15, z = pos.z() & 15;
        if (x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15) return false;
        ChunkCache cache = (ChunkCache) world;
        if (!cache.isChunkLoaded(pos)) return false;
        Chunk chunk = cache.getChunk(pos);
        if (chunk.getClass() != Chunk.class) return false;
        ChunkSection section = chunk.getSection(pos.y() >> 4);
        if (section.getClass() != ChunkSection.class || section.blocks == null) return false;

        short[] blocks = section.blocks;
        int cell = BlockCells.index(x, y, z), id = blocks[cell] & BlockCells.ID_MASK;
        if (id == 0 || Blocks.getBlock(id) != source.block) return false;
        if (!(model instanceof CompiledModelView view) || !view.btaopt$cullable()) return false;
        CubeModels.Cache models = CubeModels.cache();
        models.ready(CubeModels.epoch());
        for (int step : opt$neighbours) {
            int neighbour = blocks[cell + step] & BlockCells.ID_MASK;
            boolean hides = source.forceCullSelf && neighbour == id || models.isOpaque(neighbour);
            if (!hides) return false;
        }
        return true;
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
        if (cull && (rx | ry | rz) == 0 && opt$isHidden(source, model, world, pos)) {
            if (opt$audit) {
                if (model.renderAttached(source, out, world, pos, rx, ry, rz, x, y, z, lock, true, override))
                    throw new AssertionError("hidden model emitted a face");
                if (++opt$hiddenBlocks == 1000) System.out.println("AUDIT buried cubes=1000");
            }
            return false;
        }
        return model.renderAttached(source, out, world, pos, rx, ry, rz, x, y, z, lock, cull, override);
    }
}
