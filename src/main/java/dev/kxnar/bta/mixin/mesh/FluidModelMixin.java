package dev.kxnar.bta.mixin.mesh;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.FluidCornerCache;
import net.minecraft.client.render.block.model.BlockModelFluid;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogicFluid;
import net.minecraft.core.block.BlockLogicFluidFlowing;
import net.minecraft.core.block.BlockLogicFluidStill;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.joml.primitives.AABBdc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The surface of water and lava. For each block BTA works out the height of the four corners twice, and the light
 * of the same neighbours up to four times. {@link FluidCornerCache} remembers them for one block.
 */
@Mixin(value = BlockModelFluid.class, remap = false)
abstract class FluidModelMixin {
    @Redirect(
            method = "render",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/block/Block;getBoundsFromState(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;)Lorg/joml/primitives/AABBdc;"),
            allow = 1)
    private AABBdc opt$bounds(Block<?> block, WorldSource source, TilePosc pos) {
        if (((Object) this).getClass() != BlockModelFluid.class
                || source.getClass() != ChunkCache.class
                || pos.getClass() != TilePos.class
                || block.getClass() != Block.class
                || !(block.getLogic() instanceof BlockLogicFluid fluid)
                || (fluid.getClass() != BlockLogicFluidFlowing.class && fluid.getClass() != BlockLogicFluidStill.class))
            return block.getBoundsFromState(source, pos);
        var corners = ((FluidCornerCache.Source) source).btaopt$corners(true);
        corners.start(fluid, block, (ChunkCache) source, pos);
        try {
            return block.getBoundsFromState(source, pos);
        } finally {
            corners.finish();
        }
    }

    @Redirect(
            method = "render",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/block/BlockLogicFluid;getFluidHeight(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;)F"),
            require = 4,
            allow = 4)
    private float opt$height(BlockLogicFluid fluid, WorldSource source, TilePosc pos) {
        FluidCornerCache corners = source instanceof FluidCornerCache.Source cache ? cache.btaopt$corners(false) : null;
        return corners == null ? fluid.getFluidHeight(source, pos) : corners.height(fluid, source, pos);
    }

    @Redirect(
            method = "getFluidVertexLight",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/block/Block;getLightIndex(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;)B"),
            require = 4,
            allow = 4)
    private byte opt$light(Block<?> block, WorldSource source, TilePosc pos) {
        FluidCornerCache corners = source instanceof FluidCornerCache.Source cache ? cache.btaopt$corners(false) : null;
        return corners == null ? block.getLightIndex(source, pos) : corners.light(block, source, pos);
    }

    @WrapMethod(method = "render")
    private boolean opt$clear(TessellatorGeneral t, WorldSource source, TilePosc pos, Operation<Boolean> original) {
        try {
            return original.call(t, source, pos);
        } finally {
            if (source instanceof FluidCornerCache.Source cache) {
                var corners = cache.btaopt$corners(false);
                if (corners != null) corners.clear();
            }
        }
    }
}
