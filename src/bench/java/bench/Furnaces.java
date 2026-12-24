package bench;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.block.entity.TileEntityFurnace;
import net.minecraft.core.block.entity.TileEntityFurnaceBlast;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.data.registry.recipe.RecipeSymbol;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;
import net.minecraft.core.player.inventory.container.Container;

/**
 * Times ticks of furnaces and blast furnaces, and prints checksums of what they have made and of which items the recipes
 * take. Those have to be the same in every client. The furnaces are not in the world, so nothing else about it changes.
 */
final class Furnaces extends Step {
    private static final int TICKS = 600;
    private static final int INPUT = 0, FUEL = 1, SECOND_INPUT = 2;

    @Override
    void begin() {
        var inputs = inputs();
        time("furnace", make(TileEntityFurnace::new, inputs, INPUT));
        time("blast furnace", make(TileEntityFurnaceBlast::new, inputs, INPUT, SECOND_INPUT));
        compareWithEveryRecipe(inputs);
    }

    @Override
    boolean frame(long now, double seconds) {
        return true;
    }

    /** Everything that a recipe takes, and two things that none of them does. */
    private static List<ItemStack> inputs() {
        var inputs = new ArrayList<ItemStack>();
        for (var recipe : Registries.RECIPES.getAllRecipes()) {
            if (!(recipe.getInput() instanceof RecipeSymbol symbol)) continue;
            for (var item : symbol.resolve()) {
                var input = item.copy();
                input.stackSize = Math.min(8, input.getMaxStackSize());
                boolean anyMetadata = input.getMetadata() < 0;
                if (anyMetadata) input.setMetadata(0);
                inputs.add(input);
            }
        }
        inputs.add(new ItemStack(Items.FOOD_APPLE, 8));
        inputs.add(new ItemStack(Items.DIAMOND, 8));
        return inputs;
    }

    private static List<TileEntity> make(Supplier<TileEntity> kind, List<ItemStack> inputs, int... inputSlots) {
        var furnaces = new ArrayList<TileEntity>();
        for (int i = 0; i < Options.FURNACES; i++) {
            var furnace = kind.get();
            var container = (Container) furnace;
            for (int slot : inputSlots)
                container.setItem(
                        slot, inputs.get((i * 7 + slot) % inputs.size()).copy());
            container.setItem(FUEL, new ItemStack(Items.COAL, 64));
            furnaces.add(furnace);
        }
        return furnaces;
    }

    private static void time(String name, List<TileEntity> furnaces) {
        long shortest = Long.MAX_VALUE, sum = 0;
        for (int tick = 0; tick < TICKS; tick++) {
            long start = System.nanoTime();
            for (var furnace : furnaces) furnace.tick();
            long nanos = System.nanoTime() - start;
            sum += nanos;
            shortest = Math.min(shortest, nanos);
        }
        int contents = 1;
        for (var furnace : furnaces) {
            var container = (Container) furnace;
            for (int slot = 0; slot < container.getContainerSize(); slot++) {
                var item = container.getItem(slot);
                int hash = item == null ? 0 : Objects.hash(item.itemID, item.stackSize, item.getMetadata());
                contents = contents * 31 + hash;
            }
        }
        System.out.printf(
                Locale.ROOT,
                "BENCH %s count=%d mean=%.3fms best=%.3fms contents=%08x%n",
                name,
                furnaces.size(),
                sum / 1e6 / TICKS,
                shortest / 1e6,
                contents);
    }

    private static void compareWithEveryRecipe(List<ItemStack> items) {
        int matches = 0, checksum = 1;
        for (var recipe : Registries.RECIPES.getAllRecipes()) {
            if (!(recipe.getInput() instanceof RecipeSymbol symbol)) continue;
            for (var item : items)
                for (int metadata = 0; metadata < 3; metadata++) {
                    var changed = item.copy();
                    changed.setMetadata(metadata);
                    boolean isMatch = symbol.matches(changed);
                    if (isMatch) matches++;
                    checksum = checksum * 31 + Boolean.hashCode(isMatch);
                }
        }
        System.out.printf("BENCH ingredients items=%d matches=%d checksum=%08x%n", items.size(), matches, checksum);
    }
}
