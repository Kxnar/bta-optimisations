package dev.kxnar.bta.mixin.save;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.save.SaveThread;
import dev.kxnar.bta.save.WorldCloser;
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
    @WrapMethod(method = "run")
    private void opt$reportFailure(Operation<Void> run) {
        try {
            run.call();
        } catch (Throwable failure) {
            SaveThread.failed(failure);
            throw failure;
        }
    }

    @Redirect(
            method = "run",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/ChunkLoaderRegion;saveChunk(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/chunk/Chunk;)V"),
            allow = 1)
    private void opt$write(ChunkLoaderRegion loader, World world, Chunk chunk) throws IOException {
        try {
            WorldCloser.writeChunk(loader, world, chunk);
        } catch (RuntimeException | Error failure) {
            // The last chunk has already left the queue. Report the failure before BTA releases its lock.
            SaveThread.failed(failure);
            throw failure;
        }
    }
}
