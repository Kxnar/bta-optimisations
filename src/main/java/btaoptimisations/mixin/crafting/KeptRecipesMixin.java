package btaoptimisations.mixin.crafting;

import btaoptimisations.crafting.KeptRecipes;
import btaoptimisations.startup.Audit;
import java.util.List;
import net.minecraft.core.data.registry.Registry;
import net.minecraft.core.data.registry.recipe.RecipeEntryBase;
import net.minecraft.core.data.registry.recipe.RecipeRegistry;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryBlastFurnace;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryFurnace;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryTrommel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Furnaces, blast furnaces and trommels ask for all of their recipes in every tick. BTA goes through every recipe of the
 * game each time to find them.
 */
final class KeptRecipesMixin {
    private KeptRecipesMixin() {}

    @Mixin(value = RecipeRegistry.class, remap = false)
    abstract static class Lists {
        @Unique
        private final KeptRecipes<RecipeEntryFurnace> opt$furnace = new KeptRecipes<>();

        @Unique
        private final KeptRecipes<RecipeEntryBlastFurnace> opt$blastFurnace = new KeptRecipes<>();

        @Unique
        private final KeptRecipes<RecipeEntryTrommel> opt$trommel = new KeptRecipes<>();

        @Unique
        private <T extends RecipeEntryBase<?, ?, ?>> void opt$reuse(
                KeptRecipes<T> kept, CallbackInfoReturnable<List<T>> cir) {
            var recipes = kept.get((RecipeRegistry) (Object) this);
            if (recipes != null && !Audit.ON) cir.setReturnValue(recipes);
        }

        @Unique
        private <T extends RecipeEntryBase<?, ?, ?>> void opt$keep(
                KeptRecipes<T> kept, CallbackInfoReturnable<List<T>> cir) {
            var registry = (RecipeRegistry) (Object) this;
            var recipes = kept.get(registry);
            if (Audit.ON && recipes != null) Audit.check("lists of recipes", recipes.equals(cir.getReturnValue()));
            // Nobody can change this list, so it can be given to everyone.
            kept.put(registry, cir.getReturnValue());
        }

        @Inject(method = "getAllFurnaceRecipes", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$reuseFurnace(CallbackInfoReturnable<List<RecipeEntryFurnace>> cir) {
            opt$reuse(opt$furnace, cir);
        }

        @Inject(method = "getAllFurnaceRecipes", at = @At("TAIL"), allow = 1)
        private void opt$keepFurnace(CallbackInfoReturnable<List<RecipeEntryFurnace>> cir) {
            opt$keep(opt$furnace, cir);
        }

        @Inject(method = "getAllBlastFurnaceRecipes", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$reuseBlastFurnace(CallbackInfoReturnable<List<RecipeEntryBlastFurnace>> cir) {
            opt$reuse(opt$blastFurnace, cir);
        }

        @Inject(method = "getAllBlastFurnaceRecipes", at = @At("TAIL"), allow = 1)
        private void opt$keepBlastFurnace(CallbackInfoReturnable<List<RecipeEntryBlastFurnace>> cir) {
            opt$keep(opt$blastFurnace, cir);
        }

        @Inject(method = "getAllTrommelRecipes", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$reuseTrommel(CallbackInfoReturnable<List<RecipeEntryTrommel>> cir) {
            opt$reuse(opt$trommel, cir);
        }

        @Inject(method = "getAllTrommelRecipes", at = @At("TAIL"), allow = 1)
        private void opt$keepTrommel(CallbackInfoReturnable<List<RecipeEntryTrommel>> cir) {
            opt$keep(opt$trommel, cir);
        }
    }

    @Mixin(value = Registry.class, remap = false)
    abstract static class Changes {
        @Inject(
                method = {"register", "unregister"},
                at = {@At("HEAD"), @At("RETURN")},
                require = 4)
        private void opt$changed(CallbackInfo ci) {
            KeptRecipes.registryChanged();
        }
    }
}
