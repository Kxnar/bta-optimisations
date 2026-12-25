package dev.kxnar.bta.mixin.save;

import dev.kxnar.bta.save.ChunkSaveBatch;
import java.io.IOException;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = "net.minecraft.core.world.chunk.ChunkLoaderRegionAsync$ChunkSaveThread", remap = false)
abstract class SaveWorkerMixin {
    @Redirect(
            method = "run",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/ChunkLoaderRegion;saveChunk(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/chunk/Chunk;)V"),
            allow = 1)
    private void opt$batch(ChunkLoaderRegion loader, World world, Chunk chunk) throws IOException {
        ChunkSaveBatch.write(loader, world, chunk);
    }
}
