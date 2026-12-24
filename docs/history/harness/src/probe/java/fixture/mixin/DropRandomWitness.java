package fixture.mixin;

import fixture.PopulationShadow;
import net.minecraft.core.entity.EntityItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Only the disposable population comparison controls the non-world item random source. */
@Mixin(value = EntityItem.class, remap = false)
abstract class DropRandomWitness {
    @Redirect(
            method = "<init>(Lnet/minecraft/core/world/World;DDDLnet/minecraft/core/item/ItemStack;)V",
            at = @At(value = "INVOKE", target = "Ljava/lang/Math;random()D"),
            require = 4,
            allow = 4)
    private double itemRandom() {
        return PopulationShadow.itemRandom();
    }
}
