package btaoptimisations.mixin.save;

import btaoptimisations.save.WorldCloser;
import java.io.IOException;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The thread that saves chunks. */
@Mixin(targets = "net.minecraft.core.world.chunk.ChunkLoaderRegionAsync$ChunkSaveThread", remap = false)
abstract class SaveThreadMixin {
    @Redirect(
            method = "run",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/ChunkLoaderRegion;saveChunk(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/chunk/Chunk;)V"),
            allow = 1)
    private void opt$write(ChunkLoaderRegion loader, World world, Chunk chunk) throws IOException {
        WorldCloser.writeChunk(loader, world, chunk);
    }
}
