package dev.kxnar.bta.mixin;

import dev.kxnar.bta.GuideGroups;
import java.util.*;
import net.minecraft.client.gui.guidebook.crafting.GuidebookSectionCrafting;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryCrafting;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value=GuidebookSectionCrafting.class, remap=false)
abstract class GuideMixin {
    @Unique private static volatile GuideGroups opt$groups;

    @Inject(method="consolidateGroups", at=@At("HEAD"), cancellable=true, allow=1)
    private static void opt$group(List<RecipeEntryCrafting<?, ?>> recipes,
                                  CallbackInfoReturnable<List<RecipeEntryCrafting<?, ?>>> cir) {
        if (recipes.getClass() != ArrayList.class) return;
        GuideGroups order = opt$groups;
        if (order == null || !order.matches(recipes)) opt$groups = order = new GuideGroups(recipes);
        cir.setReturnValue(order.apply(recipes));
    }
}
