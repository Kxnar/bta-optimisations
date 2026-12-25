package btaoptimisations.crafting;

import java.util.List;
import net.minecraft.core.data.registry.recipe.RecipeEntryBase;
import net.minecraft.core.data.registry.recipe.RecipeGroup;
import net.minecraft.core.data.registry.recipe.RecipeNamespace;
import net.minecraft.core.data.registry.recipe.RecipeRegistry;

/** The list of all recipes of one kind, until a registry changes. Any thread may use it. */
public final class KeptRecipes<T extends RecipeEntryBase<?, ?, ?>> {
    private record Kept<T>(List<T> recipes, int registryChanges, int size) {}

    /** Counts the changes to all registries of the game. */
    private static volatile int registryChanges;

    private static final int UNKNOWN_SIZE = -1;

    private volatile Kept<T> kept;

    /** To be called before and after each change, as BTA may ask for recipes in the middle of one. */
    public static synchronized void registryChanged() {
        registryChanges++;
    }

    /** Returns null if the list is not known, or not any more. */
    public List<T> get(RecipeRegistry registry) {
        var kept = this.kept;
        boolean isValid = kept != null && kept.registryChanges == registryChanges && kept.size == sizeOf(registry);
        return isValid ? kept.recipes : null;
    }

    public void put(RecipeRegistry registry, List<T> recipes) {
        int size = sizeOf(registry);
        kept = size == UNKNOWN_SIZE ? null : new Kept<>(recipes, registryChanges, size);
    }

    /**
     * The number of recipes of all kinds. An iterator can remove a recipe without anybody being told, and this shows it.
     * Unknown if another mod has a registry of its own, which could give other recipes each time.
     */
    private static int sizeOf(RecipeRegistry registry) {
        if (registry.getClass() != RecipeRegistry.class) return UNKNOWN_SIZE;
        int size = 0;
        for (RecipeNamespace namespace : registry) {
            if (namespace.getClass() != RecipeNamespace.class) return UNKNOWN_SIZE;
            for (RecipeGroup<?> group : namespace) {
                if (group.getClass() != RecipeGroup.class) return UNKNOWN_SIZE;
                size += group.size();
            }
        }
        return size;
    }
}
