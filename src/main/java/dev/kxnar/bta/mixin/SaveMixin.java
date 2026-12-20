package dev.kxnar.bta.mixin;

import dev.kxnar.bta.SaveQueue;
import java.util.*;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=ChunkLoaderRegionAsync.class, remap=false)
abstract class SaveMixin {
    @Shadow @Final @Mutable private static Queue<Chunk> chunksToSave;
    @Shadow @Final @Mutable private static Queue<World> worldsToSave;
    @Shadow @Final @Mutable private static Queue<ChunkLoaderRegion> chunkLoaders;

    @Inject(method="<clinit>", at=@At(value="INVOKE", target="Lnet/minecraft/core/world/chunk/ChunkLoaderRegionAsync$ChunkSaveThread;start()V"), allow=1)
    private static void opt$queues(CallbackInfo ci) {
        if (chunksToSave.getClass() == LinkedList.class && worldsToSave.getClass() == LinkedList.class
                && chunkLoaders.getClass() == LinkedList.class && chunksToSave.isEmpty()
                && worldsToSave.isEmpty() && chunkLoaders.isEmpty()) {
            chunksToSave = new SaveQueue<>(Chunk.class);
            worldsToSave = new ArrayDeque<>();
            chunkLoaders = new ArrayDeque<>();
        }
    }
}
