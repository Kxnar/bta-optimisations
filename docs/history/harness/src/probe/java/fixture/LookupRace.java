package fixture;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.pos.ChunkPos;

/** Hold a generation request inside the first wake, before it can read a chunk. */
final class LookupRace {
    private static void waitForWorker(long deadline) throws Exception {
        if (System.nanoTime() >= deadline) throw new AssertionError("worker transition timed out");
        Thread.sleep(1);
    }

    static void verify(Minecraft minecraft) throws Exception {
        var fabric = FabricLoader.getInstance();
        if (!fabric.isModLoaded("btaoptimisations") || fabric.isModLoaded("halplibe")) return;
        var w = minecraft.currentWorld;
        var provider = w.getChunkProvider();
        var worker = (ChunkProviderThreaded.ChunkGenThread) Scenario.field(provider, "genThread");
        var parked = worker.getClass().getMethod("btaopt$parked");
        var current = provider.getClass().getMethod("btaopt$current", int.class, int.class);
        var loaded = (Map<?, ?>) Scenario.field(provider, "loadedChunks");
        // The resident index replaces the loaded map as the worker's
        // membership monitor. Keep the original rendezvous for older builds.
        Object membership = loaded;
        try {
            Object index = provider.getClass().getMethod("btaopt$residents").invoke(provider);
            if (index != null) membership = index;
        } catch (NoSuchMethodException older) {
            /* Original provider. */
        }
        var prepared = (Map<?, ?>) Scenario.field(provider, "preparedUndecoratedChunks");
        var key = new ChunkPos(minecraft.thePlayer);
        var other = new ChunkPos(11371, -20194);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!(boolean) parked.invoke(worker)) waitForWorker(deadline);
        var cached = provider.provideChunk(key, true);
        if (current.invoke(provider, key.x, key.z) != cached) throw new AssertionError("idle cursor missing");
        synchronized (membership) {
            worker.queueChunk(other);
            while (worker.getState() != Thread.State.BLOCKED) waitForWorker(deadline);
            if (current.invoke(provider, key.x, key.z) != null || (boolean) parked.invoke(worker))
                throw new AssertionError("lookup remained accessible during wake");
        }
        // Consume only the remote, unpublished fixture result. Leave ordinary queued work alone.
        while (!(boolean) parked.invoke(worker)) waitForWorker(deadline);
        synchronized (prepared) {
            if (prepared.remove(other) == null || !prepared.isEmpty())
                throw new AssertionError("in-flight result missing");
        }
        if (provider.provideChunk(key, true) != cached || current.invoke(provider, key.x, key.z) != cached)
            throw new AssertionError("cursor did not recover");
        System.out.println("AUDIT cursor disabled across first wake");
    }
}
