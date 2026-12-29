package dev.kxnar.bta.mixin.save;

import dev.kxnar.bta.save.SaveQueue;
import dev.kxnar.bta.save.SaveThread;
import dev.kxnar.bta.save.WorldCloser;
import java.util.ArrayDeque;
import java.util.LinkedList;
import java.util.Queue;
import java.util.concurrent.locks.Lock;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import net.minecraft.core.world.chunk.ChunkLoaderRegionAsync;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The list of chunks that wait to be saved. BTA goes through all of it to see if a chunk is in it, and {@link
 * SaveQueue} does not have to.
 */
@Mixin(value = ChunkLoaderRegionAsync.class, remap = false)
abstract class SaveQueueMixin {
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
        WorldCloser.await();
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

    /**
     * The save thread takes a chunk off the list before it has written it, but holds the lock until then.
     * BTA only looks at the list, and could unload the last chunk too early.
     */
    @Inject(method = "isSaving", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$isSaving(CallbackInfoReturnable<Boolean> cir) {
        if (WorldCloser.isBusy() || !lockChunksToSave.tryLock()) {
            cir.setReturnValue(true);
            return;
        }
        try {
            SaveThread.checkFailure();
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
            var chunks = new SaveQueue<Chunk>(Chunk.class);
            chunksToSave = chunks;
            worldsToSave = new ArrayDeque<>();
            chunkLoaders = new ArrayDeque<>();
            SaveThread.register(chunks, worldsToSave, lockChunksToSave);
        }
    }
}
