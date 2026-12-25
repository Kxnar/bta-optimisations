package btaoptimisations.mixin.worldgen;

import btaoptimisations.worldgen.SingleThreadRandom;
import java.util.Random;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkDecoratorOverworld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The random numbers of one decoration never leave its thread, so they need not be safe with several. */
@Mixin(value = ChunkDecoratorOverworld.class, remap = false)
abstract class DecorationRandomMixin {
    @Redirect(method = "decorate", at = @At(value = "NEW", target = "(J)Ljava/util/Random;"), require = 2, allow = 2)
    private Random opt$newRandom(long seed) {
        return new SingleThreadRandom(seed);
    }
}
