package btaoptimisations.mixin.worldgen;

import btaoptimisations.worldgen.BiomeTable;
import net.minecraft.core.world.biome.data.BiomeRangeLookup;
import net.minecraft.core.world.biome.data.BiomeRangeMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While the game starts, see {@link BiomeTable}. */
@Mixin(value = BiomeRangeLookup.class, remap = false)
abstract class BiomeTableMixin {
    @Shadow
    @Final
    private byte[] lookup;

    @Unique
    private boolean opt$filled;

    @Inject(
            method = "<init>",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Ljava/util/concurrent/Executors;newFixedThreadPool(I)Ljava/util/concurrent/ExecutorService;"),
            allow = 1)
    private void opt$fill(BiomeRangeMap ranges, int steps, CallbackInfo ci) {
        opt$filled = BiomeTable.fill(ranges, steps, lookup);
    }

    @Inject(method = "setupSubTask", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$nothingLeftToDo(CallbackInfo ci) {
        if (opt$filled) ci.cancel();
    }
}
