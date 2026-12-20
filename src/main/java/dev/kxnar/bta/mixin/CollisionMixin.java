package dev.kxnar.bta.mixin;

import java.util.List;
import net.minecraft.core.block.*;
import net.minecraft.core.world.*;
import net.minecraft.core.world.pos.*;
import org.joml.primitives.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=BlockLogic.class, remap=false)
abstract class CollisionMixin {
    @Shadow @Final protected AABBd bounds;

    // Only fixed-shape logic with the original bounds, collision and list methods.
    // Leave all entity and block filters and every loaded-chunk probe in place.
    @Redirect(method="getCollisionAABBs", at=@At(value="INVOKE", target=
        "Lnet/minecraft/core/block/BlockLogic;getCollisionAABB(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;)Lorg/joml/primitives/AABBdc;"), allow=1)
    private AABBdc opt$prune(BlockLogic logic, WorldSource source, TilePosc pos,
                              World world, TilePosc original, AABBdc sweep, List<AABBdc> output) {
        Class<?> type = logic.getClass();
        if ((type == BlockLogic.class || type == BlockLogicStone.class || type == BlockLogicBedrock.class)
                && pos.getClass() == TilePos.class && sweep.getClass() == AABBd.class) {
            if (sweep.maxX() <= bounds.minX + pos.x() || sweep.minX() >= bounds.maxX + pos.x()
                    || sweep.maxZ() <= bounds.minZ + pos.z() || sweep.minZ() >= bounds.maxZ + pos.z()
                    || sweep.maxY() <= bounds.minY + pos.y() || sweep.minY() >= bounds.maxY + pos.y()) return null;
        }
        return logic.getCollisionAABB(source, pos);
    }
}
