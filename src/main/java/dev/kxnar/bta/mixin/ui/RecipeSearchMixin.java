package dev.kxnar.bta.mixin.ui;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.data.registry.recipe.RecipeRegistry;
import net.minecraft.core.data.registry.recipe.RecipeSymbol;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryCrafting;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryCraftingShaped;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryCraftingShapeless;
import net.minecraft.core.player.inventory.container.ContainerCrafting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Which recipe matches the crafting grid. BTA tries all of them with each change. We first compare the number of
 * ingredients with the number of items, which leaves out most.
 */
@Mixin(value = RecipeRegistry.class, remap = false)
abstract class RecipeSearchMixin {
    @Shadow
    private ArrayList<RecipeEntryCrafting<?, ?>> recipeCache;

    /** BTA wraps the list in a new object, twice for each recipe. */
    @Redirect(
            method = "findMatchingCraftingRecipe",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/data/registry/recipe/RecipeRegistry;getAllCraftingRecipes()Ljava/util/List;"),
            require = 2,
            allow = 2)
    private List<RecipeEntryCrafting<?, ?>> opt$recipes(RecipeRegistry registry) {
        if (registry.getClass() == RecipeRegistry.class && recipeCache != null) return recipeCache;
        return registry.getAllCraftingRecipes();
    }

    @Redirect(
            method = "findMatchingCraftingRecipe",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/data/registry/recipe/entry/RecipeEntryCrafting;matches(Lnet/minecraft/core/player/inventory/container/ContainerCrafting;)Z"),
            allow = 1)
    private boolean opt$possible(RecipeEntryCrafting<?, ?> recipe, ContainerCrafting grid) {
        if (grid.getClass() == ContainerCrafting.class) {
            if (recipe.getClass() == RecipeEntryCraftingShaped.class) {
                var shaped = (RecipeEntryCraftingShaped) recipe;
                RecipeSymbol[] ingredients = shaped.getInput();
                if (ingredients != null
                        && shaped.recipeWidth > 0
                        && shaped.recipeHeight > 0
                        && shaped.recipeWidth <= 3
                        && shaped.recipeHeight <= 3
                        && ingredients.length == shaped.recipeWidth * shaped.recipeHeight) {
                    int needed = 0;
                    for (var symbol : ingredients) {
                        if (symbol == null) continue;
                        if (symbol.getClass() != RecipeSymbol.class) return recipe.matches(grid);
                        needed++;
                    }
                    if (needed != opt$occupied(grid)) return false;
                }
            } else if (recipe.getClass() == RecipeEntryCraftingShapeless.class) {
                var symbols = ((RecipeEntryCraftingShapeless) recipe).getInput();
                if (symbols != null && symbols.getClass() == ArrayList.class) {
                    for (int i = 0; i < symbols.size(); i++) {
                        var symbol = symbols.get(i);
                        if (symbol == null || symbol.getClass() != RecipeSymbol.class) return recipe.matches(grid);
                    }
                    if (symbols.size() != opt$occupied(grid)) return false;
                }
            }
        }
        return recipe.matches(grid);
    }

    @Unique
    private static int opt$occupied(ContainerCrafting grid) {
        int count = 0;
        for (int x = 0; x < 3; x++) for (int y = 0; y < 3; y++) if (grid.getItemStackAt(x, y) != null) count++;
        return count;
    }
}
