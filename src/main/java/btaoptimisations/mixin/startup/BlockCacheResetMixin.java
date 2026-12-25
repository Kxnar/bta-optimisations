package btaoptimisations.mixin.startup;

import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** BTA clears its tables about blocks once for each block that there is, instead of just once. */
@Mixin(value = Blocks.class, remap = false)
abstract class BlockCacheResetMixin {
    /** The method only uses the list of blocks for the number of rounds. */
    @Redirect(
            method = "resetCaches",
            at =
                    @At(
                            value = "FIELD",
                            target = "Lnet/minecraft/core/block/Blocks;blocksList:[Lnet/minecraft/core/block/Block;"),
            allow = 1)
    private static Block<?>[] opt$once() {
        return new Block<?>[1];
    }
}
