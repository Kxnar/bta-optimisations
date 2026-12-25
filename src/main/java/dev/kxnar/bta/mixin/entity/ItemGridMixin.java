package dev.kxnar.bta.mixin.entity;

import dev.kxnar.bta.entity.MovingEntityGrid;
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

@Mixin(value = ChunkSection.class, remap = false)
abstract class ItemGridMixin {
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
        if (collidableEntities.size() < 8
                || box == null
                || box.getClass() != AABBd.class
                || out == null
                || out.getClass() != ObjectArrayList.class
                || chunk.world.getClass() != WorldClient.class
                || ((Object) this).getClass() != ChunkSection.class) return;
        if (opt$boats == null) opt$boats = MovingEntityGrid.build(collidableEntities, true);
        if (opt$boats != null && opt$boats.query(collidableEntities, (AABBd) box, out, false, null)) ci.cancel();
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

    // A mixed query can reuse a grid already built by an item query. Boats,
    // minecarts and every other non-item are always rechecked against live bounds.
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
                && opt$items.query(entities, (AABBd) box, out, false, exclude)) ci.cancel();
    }

    @Inject(
            method = "getEntitiesWithin(Ljava/lang/Class;Lorg/joml/primitives/AABBdc;Ljava/util/List;)V",
            at = @At("HEAD"),
            cancellable = true,
            allow = 1)
    private void opt$items(Class<?> type, AABBdc box, List<Entity> out, CallbackInfo ci) {
        if (type != EntityItem.class
                || entities.size() < 48
                || box == null
                || box.getClass() != AABBd.class
                || out == null
                || out.getClass() != ObjectArrayList.class
                || chunk.world.getClass() != WorldClient.class
                || ((Object) this).getClass() != ChunkSection.class) return;
        if (opt$items == null) opt$items = MovingEntityGrid.build(entities);
        if (opt$items != null && opt$items.query(entities, (AABBd) box, out, true, null)) ci.cancel();
    }
}
