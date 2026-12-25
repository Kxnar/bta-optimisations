package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ItemModels;
import java.util.Map;
import net.minecraft.client.render.item.model.ItemModelDispatcher;
import net.minecraft.client.util.dispatch.Dispatcher;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Dispatcher.class, remap = false)
abstract class ItemModelsMixin {
    @Shadow
    @Final
    @Mutable
    protected Map<Object, Object> dispatches;

    @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
    private void opt$items(CallbackInfo ci) {
        if (((Object) this).getClass() == ItemModelDispatcher.class && dispatches.isEmpty())
            dispatches = new ItemModels(dispatches);
    }
}
