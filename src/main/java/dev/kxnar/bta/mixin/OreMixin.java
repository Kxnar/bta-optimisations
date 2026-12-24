package dev.kxnar.bta.mixin;

import dev.kxnar.bta.site.*;
import it.unimi.dsi.fastutil.ints.Int2IntArrayMap;
import java.util.Random;
import net.minecraft.core.world.World;
import net.minecraft.core.world.generate.feature.WorldFeatureOre;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = WorldFeatureOre.class, remap = false)
abstract class OreMixin {
    @Shadow
    @Final
    private int minableBlockId;

    @Shadow
    @Final
    private int numberOfBlocks;

    @Shadow
    @Final
    private Int2IntArrayMap variantMap;

    @Inject(
            method =
                    "place(Lnet/minecraft/core/world/World;Ljava/util/Random;Lnet/minecraft/core/world/pos/TilePosc;)Z",
            at = @At("HEAD"),
            cancellable = true,
            allow = 1)
    private void opt$place(World world, Random random, TilePosc pos, CallbackInfoReturnable<Boolean> cir) {
        if (!(world instanceof SiteWorld site) || ((Object) this).getClass() != WorldFeatureOre.class) return;
        site.vein(random, pos, minableBlockId, numberOfBlocks, variantMap);
        cir.setReturnValue(true);
    }
}
