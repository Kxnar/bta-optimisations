package dev.kxnar.bta.mixin;

import dev.kxnar.bta.site.Caves;
import net.minecraft.core.world.generate.CavesLargeFeature;
import org.spongepowered.asm.mixin.*;

@Mixin(value = CavesLargeFeature.class, remap = false)
abstract class CavesMixin implements Caves.Source {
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
