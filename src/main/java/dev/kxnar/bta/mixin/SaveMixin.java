package dev.kxnar.bta.mixin;

import dev.kxnar.bta.SaveQueue;
import java.util.*;
import java.util.concurrent.locks.Lock;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value = ChunkLoaderRegionAsync.class, remap = false)
abstract class SaveMixin {
    @Shadow
    @Final
    private static Lock lockChunksToSave;

    @Shadow
    @Final
    @Mutable
    private static Queue<Chunk> chunksToSave;

    @Shadow
    @Final
    @Mutable
    private static Queue<World> worldsToSave;

    @Shadow
    @Final
    @Mutable
    private static Queue<ChunkLoaderRegion> chunkLoaders;

    @Shadow
    @Final
    private ChunkLoaderRegion chunkLoaderRegion;

    @Inject(method = "chunkExists", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$exists(World world, int x, int z, CallbackInfoReturnable<Boolean> cir) {
        dev.kxnar.bta.FinalWrites.await();
        if (!(chunksToSave instanceof SaveQueue<?> queue)) return;
        boolean pending;
        lockChunksToSave.lock();
        try {
            pending = queue.pending(worldsToSave, world, x, z);
        } finally {
            lockChunksToSave.unlock();
        }
        cir.setReturnValue(pending || chunkLoaderRegion.chunkExists(world, x, z));
    }

    // The save thread removes the last chunk BEFORE serialisation and holds the lock
    // until the write returns. A bare empty check can let changeWorld unload it early.
    @Inject(method = "isSaving", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$barrier(CallbackInfoReturnable<Boolean> cir) {
        if (dev.kxnar.bta.FinalWrites.busy() || !lockChunksToSave.tryLock()) {
            cir.setReturnValue(true);
            return;
        }
        try {
            cir.setReturnValue(!chunksToSave.isEmpty());
        } finally {
            lockChunksToSave.unlock();
        }
    }

    @Inject(
            method = "<clinit>",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/core/world/chunk/ChunkLoaderRegionAsync$ChunkSaveThread;start()V"),
            allow = 1)
    private static void opt$queues(CallbackInfo ci) {
        if (chunksToSave.getClass() == LinkedList.class
                && worldsToSave.getClass() == LinkedList.class
                && chunkLoaders.getClass() == LinkedList.class
                && chunksToSave.isEmpty()
                && worldsToSave.isEmpty()
                && chunkLoaders.isEmpty()) {
            chunksToSave = new SaveQueue<>(Chunk.class);
            worldsToSave = new ArrayDeque<>();
            chunkLoaders = new ArrayDeque<>();
            dev.kxnar.bta.SaveBatch.register(chunksToSave, worldsToSave, chunkLoaders, lockChunksToSave);
        }
    }
}
