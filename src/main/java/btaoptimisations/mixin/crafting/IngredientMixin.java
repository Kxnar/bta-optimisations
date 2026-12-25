package btaoptimisations.mixin.crafting;

import btaoptimisations.startup.Audit;
import com.mojang.nbt.tags.CompoundTag;
import java.util.List;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.data.registry.recipe.RecipeSymbol;
import net.minecraft.core.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Whether an item is the right one for a recipe. BTA first copies everything that would be right, only to multiply amounts
 * that it does not look at. This compares with the items themselves.
 */
@Mixin(value = RecipeSymbol.class, remap = false)
abstract class IngredientMixin {
    @Shadow
    private List<ItemStack> override;

    @Shadow
    private String itemGroup;

    @Shadow
    private ItemStack stack;

    @Shadow
    private boolean isNBTPresentAndEqual(CompoundTag wanted, CompoundTag actual) {
        throw new AssertionError();
    }

    /** BTA takes any data if this is what a recipe asks for. */
    @Unique
    private static final int opt$ANY_METADATA = -1;

    @Unique
    private static boolean opt$comparing;

    @Inject(method = "matches", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$compare(ItemStack actual, CallbackInfoReturnable<Boolean> cir) {
        if (actual == null || opt$comparing || ((Object) this).getClass() != RecipeSymbol.class) return;
        // See RecipeSymbol.resolve: a list of its own replaces everything else. Otherwise there is a group, a single
        // item, or both.
        boolean hasGroup = override == null && itemGroup != null;
        List<ItemStack> group = hasGroup ? Registries.ITEM_GROUPS.getItem(itemGroup) : override;
        ItemStack single = override == null ? stack : null;

        // BTA fails for some of these, and so it should.
        boolean isGroupMissing = hasGroup && group == null, isEmpty = group == null && single == null;
        if (isGroupMissing || isEmpty || group != null && !opt$areOrdinary(group)) return;
        if (single != null && single.getClass() != ItemStack.class) return;

        boolean matches = group != null && opt$isOneOf(group, actual) || single != null && opt$isSame(single, actual);
        if (Audit.ON) {
            opt$comparing = true;
            try {
                Audit.check("ingredients", ((RecipeSymbol) (Object) this).matches(actual) == matches);
            } finally {
                opt$comparing = false;
            }
        }
        cir.setReturnValue(matches);
    }

    @Unique
    private static boolean opt$areOrdinary(List<ItemStack> items) {
        for (var item : items) if (item == null || item.getClass() != ItemStack.class) return false;
        return true;
    }

    @Unique
    private boolean opt$isOneOf(List<ItemStack> group, ItemStack actual) {
        for (var item : group) if (opt$isSame(item, actual)) return true;
        return false;
    }

    @Unique
    private boolean opt$isSame(ItemStack wanted, ItemStack actual) {
        if (wanted.itemID != actual.itemID) return false;
        int metadata = wanted.getMetadata();
        if (metadata != opt$ANY_METADATA && metadata != actual.getMetadata()) return false;
        var data = wanted.getData();
        return data == null || data.getValue().isEmpty() || isNBTPresentAndEqual(data, actual.getData());
    }
}
