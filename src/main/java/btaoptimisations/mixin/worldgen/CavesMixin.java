package btaoptimisations.mixin.worldgen;

import btaoptimisations.worldgen.CaveCarver;
import net.minecraft.core.world.generate.CavesLargeFeature;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Tells {@link CaveCarver} between which heights caves start. */
@Mixin(value = CavesLargeFeature.class, remap = false)
abstract class CavesMixin implements CaveCarver.HeightRange {
    @Shadow
    @Final
    private int minY;

    @Shadow
    @Final
    private int maxY;

    @Override
    public int btaopt$minY() {
        return minY;
    }

    @Override
    public int btaopt$maxY() {
        return maxY;
    }
}
