package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.FluidSurface;
import net.minecraft.core.block.BlockLogicFluid;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Second half of {@link FluidModelMixin}: the bounds of a fluid are made from the heights of its four corners. */
@Mixin(value = BlockLogicFluid.class, remap = false)
abstract class FluidBoundsMixin {
    @Redirect(
            method = "getBoundsFromState",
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
}
