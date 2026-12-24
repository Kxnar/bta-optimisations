package fixture;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Queue;
import java.util.concurrent.locks.Lock;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderRegionAsync;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

final class PendingTrial {
    static void run(Minecraft minecraft, boolean timed) throws Exception {
        var world = minecraft.currentWorld;
        var directory = Files.createDirectory(Path.of("pending-test")).toFile();
        var queue = new ChunkLoaderRegionAsync(directory);
        var lock = (Lock) Scenario.field(queue, "lockChunksToSave");
        var chunks = new Chunk[128];
        for (int i = 0; i < chunks.length; i++) {
            chunks[i] = new Chunk(world, new ChunkPos(-32 + (i & 15), -32 + (i >> 4)));
            chunks[i].isTerrainPopulated = true;
        }
        RegionFileCache.loadRegionFileFromCoords(directory, -1, -1);
        lock.lock();
        try {
            if (queue.chunkExists(world, -32, -32)) throw new AssertionError("unexpected fixture chunk");
            for (Chunk chunk : chunks) queue.saveChunk(world, chunk);
            queue.saveChunk(world, chunks[0]);
            var saved = (Queue<?>) Scenario.field(queue, "chunksToSave");
            if (saved.size() != 128) throw new AssertionError("wrong pending count");
            for (int pass = 0; pass < (timed ? 4 : 1); pass++) {
                var trace = new Checks();
                int count = timed ? 131072 : 1024;
                long start = System.nanoTime();
                for (int i = 0; i < count; i++) {
                    int cell = (i * 117) & 255;
                    boolean found = queue.chunkExists(world, -32 + (cell & 15), -32 + (cell >> 4));
                    if (found != (cell < 128)) throw new AssertionError("missing or extra queued chunk");
                    trace.data.writeBoolean(found);
                }
                long time = System.nanoTime() - start;
                if (timed) System.out.println("PENDING " + pass + " " + time + " " + trace.finish());
                else trace.report("pending-1024");
            }
            if (queue.chunkExists(null, -32, -32) || queue.loadChunk(world, -32, -32) != null)
                throw new AssertionError("cross-world or premature publication");
            Chunk chunk = chunks[0];
            try {
                chunk.pos.set(-2, -2);
                if (queue.chunkExists(world, -32, -32) || !queue.chunkExists(world, -2, -2))
                    throw new AssertionError("mutable position");
            } finally {
                chunk.pos.set(-32, -32);
            }
            var duplicate = new Chunk(world, new ChunkPos(-32, -32));
            queue.saveChunk(world, duplicate);
            if (saved.size() != 129 || !queue.chunkExists(world, -32, -32))
                throw new AssertionError("coalesced distinct objects");
        } finally {
            lock.unlock();
        }
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (queue.isSaving()) {
            if (System.nanoTime() > deadline) throw new AssertionError("pending backlog");
            Thread.sleep(1);
        }
        lock.lock();
        try {
            for (Chunk chunk : chunks)
                if (!queue.chunkExists(world, chunk.pos.x, chunk.pos.z))
                    throw new AssertionError("missing committed chunk");
            if (queue.chunkExists(world, -2, -2)) throw new AssertionError("stale position");
            var last = queue.loadChunk(world, -32, -32);
            if (last == null || last.isTerrainPopulated) throw new AssertionError("last write lost");
            RegionFileCache.flushCache();
            if (!queue.chunkExists(world, -32, -32)) throw new AssertionError("cache flush lost chunk");
        } finally {
            lock.unlock();
        }
        System.out.println("FIXTURE ordered pending writes=129");
    }
}
