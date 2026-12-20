package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ItemGrid;
import net.minecraft.core.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=Entity.class, remap=false)
abstract class ItemMoveMixin {
    @Inject(method={"move","setPos","load"}, at=@At("HEAD"), require=3, allow=3)
    private void opt$enter(CallbackInfo ci) {
        if ((Object)this instanceof ItemGrid.Member member) member.btaopt$moving();
    }

    @Inject(method={"move","setPos","load"}, at=@At("RETURN"), require=3)
    private void opt$exit(CallbackInfo ci) {
        if ((Object)this instanceof ItemGrid.Member member) member.btaopt$moved();
    }
}
