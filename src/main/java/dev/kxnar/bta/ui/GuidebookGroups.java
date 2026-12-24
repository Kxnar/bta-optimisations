package dev.kxnar.bta.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.gui.guidebook.crafting.RecipeEntryCraftingGroup;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryCrafting;

/** Store only the ordering of consolidation keys. No recipes, slots, translations or pages survive a reload. */
public final class GuidebookGroups {
    private final String[] names;
    private final int[] next;
    private final BitSet heads = new BitSet();

    public GuidebookGroups(List<RecipeEntryCrafting<?, ?>> recipes) {
        names = new String[recipes.size()];
        next = new int[names.length];
        Arrays.fill(next, -1);
        Map<String, Integer> tails = new HashMap<>();
        for (int i = 0; i < names.length; i++) {
            String name = names[i] = recipes.get(i).consolidationGroup;
            Integer prior = name == null ? null : tails.put(name, i);
            if (prior == null) heads.set(i);
            else next[prior] = i;
        }
    }

    public boolean matches(List<RecipeEntryCrafting<?, ?>> recipes) {
        if (recipes.size() != names.length) return false;
        for (int i = 0; i < names.length; i++)
            if (!Objects.equals(names[i], recipes.get(i).consolidationGroup)) return false;
        return true;
    }

    public List<RecipeEntryCrafting<?, ?>> apply(List<RecipeEntryCrafting<?, ?>> recipes) {
        var result = new ArrayList<RecipeEntryCrafting<?, ?>>(heads.cardinality());
        for (int i = heads.nextSetBit(0); i >= 0; i = heads.nextSetBit(i + 1)) {
            if (next[i] < 0) result.add(recipes.get(i));
            else {
                var variants = new ArrayList<RecipeEntryCrafting<?, ?>>();
                for (int j = i; j >= 0; j = next[j]) variants.add(recipes.get(j));
                result.add(new RecipeEntryCraftingGroup(variants));
            }
        }
        return result;
    }
}
