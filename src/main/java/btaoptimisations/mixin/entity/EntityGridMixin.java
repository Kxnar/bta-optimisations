package btaoptimisations.mixin.entity;

import btaoptimisations.entity.MovingEntityGrid;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lots of items or boats in one place are slow, because each of them asks for all others that are close, and BTA
 * goes through the whole section for that. With many of them in a section we put them into a {@link
 * MovingEntityGrid} instead. It gives the same entities in the same order.
 */
@Mixin(value = ChunkSection.class, remap = false)
abstract class EntityGridMixin {
    @Shadow
    public List<Entity> entities;

    @Shadow
    @Final
    public Chunk chunk;

    @Unique
    private MovingEntityGrid opt$items, opt$boats;

    @Shadow
    public List<Entity> collidableEntities;

    @Inject(method = "getCollidableEntitiesWithin", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$boats(AABBdc box, List<Entity> out, CallbackInfo ci) {
        if (box == null
                || box.getClass() != AABBd.class
                || out == null
                || out.getClass() != ObjectArrayList.class
                || chunk.world.getClass() != WorldClient.class
                || ((Object) this).getClass() != ChunkSection.class) return;
        if (opt$boats == null) opt$boats = MovingEntityGrid.ofBoats(collidableEntities);
        if (opt$boats != null && opt$boats.find(collidableEntities, (AABBd) box, out, false, null)) ci.cancel();
    }

    @Inject(
            method = {"addEntity", "removeEntity", "onUnload"},
            at = @At("HEAD"),
            require = 3,
            allow = 3)
    private void opt$discard(CallbackInfo ci) {
        if (opt$boats != null) {
            opt$boats.drop();
            opt$boats = null;
        }
        if (opt$items != null) {
            opt$items.drop();
            opt$items = null;
        }
    }

    /** All kinds of entities. This uses the grid of the items if there is one, and looks at the others one by one. */
    @Inject(
            method =
                    "getEntitiesWithin(Lnet/minecraft/core/entity/Entity;Lorg/joml/primitives/AABBdc;Ljava/util/List;)V",
            at = @At("HEAD"),
            cancellable = true,
            allow = 1)
    private void opt$mixed(Entity exclude, AABBdc box, List<Entity> out, CallbackInfo ci) {
        if (opt$items != null
                && box != null
                && box.getClass() == AABBd.class
                && out != null
                && out.getClass() == ObjectArrayList.class
                && opt$items.find(entities, (AABBd) box, out, false, exclude)) ci.cancel();
    }

    @Inject(
            method = "getEntitiesWithin(Ljava/lang/Class;Lorg/joml/primitives/AABBdc;Ljava/util/List;)V",
            at = @At("HEAD"),
            cancellable = true,
            allow = 1)
    private void opt$items(Class<?> type, AABBdc box, List<Entity> out, CallbackInfo ci) {
        if (type != EntityItem.class
                || box == null
                || box.getClass() != AABBd.class
                || out == null
                || out.getClass() != ObjectArrayList.class
                || chunk.world.getClass() != WorldClient.class
                || ((Object) this).getClass() != ChunkSection.class) return;
        if (opt$items == null) opt$items = MovingEntityGrid.ofItems(entities);
        if (opt$items != null && opt$items.find(entities, (AABBd) box, out, true, null)) ci.cancel();
    }
}
