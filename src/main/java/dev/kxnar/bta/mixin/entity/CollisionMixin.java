package dev.kxnar.bta.mixin.entity;

import dev.kxnar.bta.entity.PlainCollisionShape;
import java.util.List;
import net.minecraft.core.block.BlockLogic;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = BlockLogic.class, remap = false)
abstract class CollisionMixin implements PlainCollisionShape {
    @Shadow
    @Final
    protected AABBd bounds;

    @Unique
    private static final ClassValue<Boolean> opt$fixed = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("getCollisionAABB", WorldSource.class, TilePosc.class)
                                        .getDeclaringClass()
                                == BlockLogic.class
                        && type.getMethod("getBoundsFromState", WorldSource.class, TilePosc.class)
                                        .getDeclaringClass()
                                == BlockLogic.class
                        && type.getMethod("getBounds").getDeclaringClass() == BlockLogic.class;
            } catch (NoSuchMethodException e) {
                return false;
            }
        }
    };

    @Unique
    private static final ClassValue<Boolean> opt$plain = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return opt$fixed.get(type)
                        && type.getMethod("collidesWithEntity", Entity.class, World.class, TilePosc.class)
                                        .getDeclaringClass()
                                == BlockLogic.class
                        && type.getMethod("getCollisionAABBs", World.class, TilePosc.class, AABBdc.class, List.class)
                                        .getDeclaringClass()
                                == BlockLogic.class;
            } catch (NoSuchMethodException e) {
                return false;
            }
        }
    };

    @Override
    public AABBd btaopt$plain() {
        return opt$plain.get(getClass()) ? bounds : null;
    }

    // Only fixed-shape logic with the original bounds, collision and list methods.
    // Leave all entity and block filters and every loaded-chunk probe in place.
    @Redirect(
            method = "getCollisionAABBs",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/block/BlockLogic;getCollisionAABB(Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;)Lorg/joml/primitives/AABBdc;"),
            allow = 1)
    private AABBdc opt$prune(
            BlockLogic logic,
            WorldSource source,
            TilePosc pos,
            World world,
            TilePosc original,
            AABBdc sweep,
            List<AABBdc> output) {
        if (opt$fixed.get(logic.getClass()) && pos.getClass() == TilePos.class && sweep.getClass() == AABBd.class) {
            if (sweep.maxX() <= bounds.minX + pos.x()
                    || sweep.minX() >= bounds.maxX + pos.x()
                    || sweep.maxZ() <= bounds.minZ + pos.z()
                    || sweep.minZ() >= bounds.maxZ + pos.z()
                    || sweep.maxY() <= bounds.minY + pos.y()
                    || sweep.minY() >= bounds.maxY + pos.y()) return null;
        }
        return logic.getCollisionAABB(source, pos);
    }
}
