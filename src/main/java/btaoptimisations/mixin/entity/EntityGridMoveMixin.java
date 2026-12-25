package btaoptimisations.mixin.entity;

import btaoptimisations.entity.MovingEntityGrid;
import net.minecraft.core.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Everything that moves an entity, for {@link EntityGridMemberMixin}. These methods call each other. */
@Mixin(value = Entity.class, remap = false)
abstract class EntityGridMoveMixin {
    @Inject(
            method = {"move", "setPos", "load", "setSize"},
            at = @At("HEAD"),
            require = 4,
            allow = 4)
    private void opt$enter(CallbackInfo ci) {
        if ((Object) this instanceof MovingEntityGrid.Member member) member.btaopt$moving();
    }

    @Inject(
            method = {"move", "setPos", "load", "setSize"},
            at = @At("RETURN"),
            require = 4)
    private void opt$exit(CallbackInfo ci) {
        if ((Object) this instanceof MovingEntityGrid.Member member) member.btaopt$moved();
    }
}
