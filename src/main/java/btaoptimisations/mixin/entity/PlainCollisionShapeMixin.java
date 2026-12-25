package btaoptimisations.mixin.entity;

import btaoptimisations.entity.PlainCollisionShape;
import java.util.List;
import net.minecraft.core.block.BlockLogic;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Tells {@link MovementSweepMixin} which blocks always have the same shape: those that do not override any of
 * the methods about collisions.
 */
@Mixin(value = BlockLogic.class, remap = false)
abstract class PlainCollisionShapeMixin implements PlainCollisionShape {
    @Shadow
    @Final
    protected AABBd bounds;

    @Unique
    private static final ClassValue<Boolean> opt$plain = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return opt$inherits(type, "getCollisionAABB", WorldSource.class, TilePosc.class)
                    && opt$inherits(type, "getBoundsFromState", WorldSource.class, TilePosc.class)
                    && opt$inherits(type, "getBounds")
                    && opt$inherits(type, "collidesWithEntity", Entity.class, World.class, TilePosc.class)
                    && opt$inherits(type, "getCollisionAABBs", World.class, TilePosc.class, AABBdc.class, List.class);
        }
    };

    @Unique
    private static boolean opt$inherits(Class<?> type, String method, Class<?>... parameters) {
        try {
            return type.getMethod(method, parameters).getDeclaringClass() == BlockLogic.class;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    @Override
    public AABBd btaopt$plain() {
        return opt$plain.get(getClass()) ? bounds : null;
    }
}
