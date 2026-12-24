package dev.kxnar.bta.mixin.ui;

import java.util.List;
import net.minecraft.core.data.registry.recipe.RecipeSymbol;
import net.minecraft.core.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Most ingredients ask for one item. If it is another, there is no need to compare the rest. */
@Mixin(value = RecipeSymbol.class, remap = false)
abstract class IngredientMixin {
    @Shadow
    private List<ItemStack> override;

    @Shadow
    private String itemGroup;

    @Shadow
    private ItemStack stack;

    @Inject(method = "matches", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$reject(ItemStack actual, CallbackInfoReturnable<Boolean> cir) {
        if (actual != null
                && ((Object) this).getClass() == RecipeSymbol.class
                && override == null
                && itemGroup == null
                && stack != null
                && stack.getClass() == ItemStack.class
                && stack.itemID != actual.itemID) cir.setReturnValue(false);
    }
}
