package dev.kxnar.bta.mixin.ui;

import dev.kxnar.bta.ui.GuidebookGroups;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.guidebook.crafting.GuidebookSectionCrafting;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryCrafting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The guidebook sorts its recipes into groups each time it is opened. {@link GuidebookGroups} remembers how. */
@Mixin(value = GuidebookSectionCrafting.class, remap = false)
abstract class GuidebookGroupsMixin {
    @Unique
    private static volatile GuidebookGroups opt$groups;

    @Inject(method = "consolidateGroups", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void opt$group(
            List<RecipeEntryCrafting<?, ?>> recipes, CallbackInfoReturnable<List<RecipeEntryCrafting<?, ?>>> cir) {
        if (recipes.getClass() != ArrayList.class) return;
        GuidebookGroups order = opt$groups;
        if (order == null || !order.matches(recipes)) opt$groups = order = new GuidebookGroups(recipes);
        cir.setReturnValue(order.apply(recipes));
    }
}
