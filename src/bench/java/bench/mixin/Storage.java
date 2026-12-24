package bench.mixin;

import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ChunkLoaderRegion.class, remap = false)
abstract class Storage {
    @Inject(method = "loadChunk", at = @At("RETURN"))
    private void bench$read(World world, int x, int z, CallbackInfoReturnable<Chunk> cir) {
        bench.Reopen.read(world, x, z, cir.getReturnValue());
    }
}
