package dev.kxnar.bta.mixin.mesh;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.FluidSurface;
import net.minecraft.client.render.block.model.BlockModelFluid;
import net.minecraft.client.render.block.model.BlockModelStandard;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogicFluid;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.TilePosc;
import org.joml.primitives.AABBdc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Draws water and lava with a {@link FluidSurface}, which remembers heights and light that BTA works out repeatedly. */
@Mixin(value = BlockModelFluid.class, remap = false)
abstract class FluidModelMixin<T extends BlockLogicFluid> extends BlockModelStandard<T> {
    private FluidModelMixin(Block<T> block) {
        super(block);
    }

    @Redirect(
            method = "render",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/block/Block;getBoundsFromState(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;)Lorg/joml/primitives/AABBdc;"),
            allow = 1)
    private AABBdc opt$bounds(Block<?> block, WorldSource source, TilePosc pos) {
        if (((Object) this).getClass() == BlockModelFluid.class && source instanceof FluidSurface.Owner owner)
            return owner.btaopt$fluidSurface().bounds(block, source, pos);
        return block.getBoundsFromState(source, pos);
    }

    @Redirect(
            method = "render",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/block/BlockLogicFluid;getSlopeAngle(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;)D"),
            allow = 1)
    private double opt$slope(BlockLogicFluid fluid, WorldSource source, TilePosc pos) {
        if (source instanceof FluidSurface.Owner owner)
            return owner.btaopt$fluidSurface().slope(fluid, source, pos);
        return fluid.getSlopeAngle(source, pos);
    }

    @WrapMethod(method = "render")
    private boolean opt$rememberSurface(
            TessellatorGeneral tessellator, WorldSource source, TilePosc pos, Operation<Boolean> render) {
        if (!(source instanceof ChunkCache world)) return render.call(tessellator, source, pos);
        var surface = ((FluidSurface.Owner) world).btaopt$fluidSurface();
        surface.begin(block.getLogic(), block, world, pos);
        try {
            return render.call(tessellator, source, pos);
        } finally {
            surface.end();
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
    private float opt$height(BlockLogicFluid fluid, WorldSource source, TilePosc corner) {
        if (source instanceof FluidSurface.Owner owner)
            return owner.btaopt$fluidSurface().height(fluid, source, corner);
        return fluid.getFluidHeight(source, corner);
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
        if (source instanceof FluidSurface.Owner owner)
            return owner.btaopt$fluidSurface().light(block, source, pos);
        return block.getLightIndex(source, pos);
    }
}
