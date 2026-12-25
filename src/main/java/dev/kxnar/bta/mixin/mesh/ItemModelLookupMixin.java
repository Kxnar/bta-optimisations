package dev.kxnar.bta.mixin.mesh;

import dev.kxnar.bta.mesh.ItemModelLookup;
import java.util.Map;
import net.minecraft.client.render.item.model.ItemModelDispatcher;
import net.minecraft.client.util.dispatch.Dispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A faster map from an item to its model. */
@Mixin(value = Dispatcher.class, remap = false)
abstract class ItemModelLookupMixin {
    @Shadow
    @Final
    @Mutable
    protected Map<Object, Object> dispatches;

    @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
    private void opt$items(CallbackInfo ci) {
        if (((Object) this).getClass() == ItemModelDispatcher.class && dispatches.isEmpty())
            dispatches = new ItemModelLookup(dispatches);
    }
}
