package dev.kxnar.bta.mixin.startup;

import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = Blocks.class, remap = false)
abstract class BlockTablesMixin {
    // In this exact build the only read of blocksList in resetCaches is the loop bound.
    // The body clears every whole array independently of the index. Registration and
    // the special translucent air flag are still performed by the original methods.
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
