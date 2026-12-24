package bench.mixin;

import bench.Reopen;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tells {@link Reopen} what was read from the save. */
@Mixin(value = ChunkLoaderRegion.class, remap = false)
abstract class ChunkReadMixin {
    @Inject(method = "loadChunk", at = @At("RETURN"))
    private void bench$read(World world, int x, int z, CallbackInfoReturnable<Chunk> cir) {
        Reopen.read(world, x, z, cir.getReturnValue());
    }
}
