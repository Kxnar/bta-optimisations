package dev.kxnar.bta.mixin.mesh;

import dev.kxnar.bta.mesh.FluidCornerCache;
import net.minecraft.core.block.BlockLogicFluid;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Second half of {@link FluidModelMixin}: the bounds of a fluid are the heights of its four corners. */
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
    private float opt$sample(BlockLogicFluid fluid, WorldSource source, TilePosc pos) {
        FluidCornerCache corners = source instanceof FluidCornerCache.Source cache ? cache.btaopt$corners(false) : null;
        if (corners != null && corners.prepared()) return corners.height(fluid, source, pos);
        float height = fluid.getFluidHeight(source, pos);
        if (corners != null) corners.record(fluid, pos, height);
        return height;
    }
}
