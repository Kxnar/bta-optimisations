package dev.kxnar.bta.mixin;

import dev.kxnar.bta.FluidCorners;
import net.minecraft.core.block.BlockLogicFluid;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=BlockLogicFluid.class,remap=false)
abstract class FluidBoundsMixin {
    @Redirect(method="getBoundsFromState",at=@At(value="INVOKE",target=
            "Lnet/minecraft/core/block/BlockLogicFluid;getFluidHeight(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;)F"),
            require=4,allow=4)
    private float opt$sample(BlockLogicFluid fluid,WorldSource source,TilePosc pos) {
        float height=fluid.getFluidHeight(source,pos);
        if (source instanceof FluidCorners.Source cache) {
            var corners=cache.btaopt$corners(false);
            if (corners!=null) corners.record(fluid,pos,height);
        }
        return height;
    }
}
