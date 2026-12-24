package dev.kxnar.bta.mixin.world;

import com.mojang.nbt.tags.CompoundTag;
import net.minecraft.core.net.command.commands.CommandClone;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = CommandClone.class, remap = false)
abstract class CloneCommandMixin {
    @Unique
    private static final CompoundTag opt$noTile = new CompoundTag();

    @Unique
    private static final boolean opt$auditClone = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$skippedTags;

    // Slot 22 has two reads. The first feeds a tile's writeToNBT, the other feeds
    // the read-only command filter. Preserve that filter even when there is no tile.
    @Redirect(method = "clone", at = @At(value = "NEW", target = "()Lcom/mojang/nbt/tags/CompoundTag;"), allow = 1)
    private static CompoundTag opt$empty() {
        if (opt$auditClone) {
            if (!opt$noTile.getValues().isEmpty()) throw new AssertionError("escaped clone tag");
            if (++opt$skippedTags == 128) System.out.println("AUDIT clone tag slots=128");
        }
        return opt$noTile;
    }

    // Materialise a unique writable tag before its first load on the tile branch.
    // The local now contains this same object for the later comparison.
    @ModifyVariable(method = "clone", index = 22, at = @At(value = "LOAD", ordinal = 0), allow = 1)
    private static CompoundTag opt$writable(CompoundTag current) {
        return current == opt$noTile ? new CompoundTag() : current;
    }
}
