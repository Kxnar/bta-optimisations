package fixture;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.concurrent.locks.Lock;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import net.minecraft.core.world.chunk.ChunkLoaderRegionAsync;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkGeneratorOverworld;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

/** Independent region files, one fixed write order. Timings include completion of all writes. */
final class SaveTrial {
    private static final ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static void idle(ChunkLoaderRegionAsync loader, Lock lock) throws Exception {
        long limit = System.nanoTime() + 30_000_000_000L;
        while (true) {
            if (System.nanoTime() > limit) throw new AssertionError("save backlog");
            if (!loader.isSaving() && lock.tryLock()) {
                try {
                    if (!loader.isSaving()) return;
                } finally {
                    lock.unlock();
                }
            }
            Thread.sleep(1);
        }
    }

    static void run(Minecraft minecraft, boolean async) throws Exception {
        var root = Files.createDirectory(Path.of("save-replay"));
        var world = minecraft.currentWorld;
        var gen = new ChunkGeneratorOverworld(world);
        var chunks = new ArrayList<Chunk>();
        for (int i = 0; i < 96; i++) chunks.add(gen.generate(-12 + i % 24, -2 + i / 24));
        var sync = new ChunkLoaderRegion(root.toFile());
        var queue = new ChunkLoaderRegionAsync(root.toFile());
        var lock = (Lock) Scenario.field(queue, "lockChunksToSave");
        var saveThread = (Thread) Scenario.field(queue, "chunkSaveThread");
        var targets = async ? (ChunkLoader) queue : sync;
        long thread = async ? saveThread.getId() : Thread.currentThread().getId();
        Method waiter = null;
        if (async && Boolean.getBoolean("btaopt.batch")) {
            waiter = Class.forName("dev.kxnar.bta.save.ChunkSaveBatch")
                    .getMethod("await", World.class, ChunkLoader.class);
        }
        long old = world.getWorldTime();
        try {
            for (int pass = 0; pass < 4; pass++) {
                idle(queue, lock);
                world.setWorldTime(47921 + pass);
                for (Chunk chunk : chunks) chunk.isTerrainPopulated = (pass & 1) == 1;
                long initialSize = world.getLevelData().getSizeOnDisk();
                long allocated = bean.getThreadAllocatedBytes(thread);
                long start = System.nanoTime();
                if (async) lock.lock();
                try {
                    for (var c : chunks) targets.saveChunk(world, c);
                } finally {
                    if (async) lock.unlock();
                }
                if (waiter != null) waiter.invoke(null, world, queue);
                if (async) idle(queue, lock);
                RegionFileCache.flushCache();
                long dt = System.nanoTime() - start;
                allocated = bean.getThreadAllocatedBytes(thread) - allocated;
                if (allocated <= 0 || queue.isSaving()) throw new AssertionError("save did not finish cleanly");
                var md = MessageDigest.getInstance("SHA-256");
                long size = 0;
                try (var files = Files.list(root.resolve("region"))) {
                    var regions = files.sorted().toList();
                    if (regions.size() != 4) throw new AssertionError("wrong region count");
                    for (var file : regions) {
                        byte[] data = Files.readAllBytes(file);
                        if ((data.length & 4095) != 0 || data.length < 12288) throw new AssertionError("short region");
                        md.update(data, 0, 4096);
                        md.update(data, 8192, data.length - 8192); // skip only the real-time header
                        size += data.length;
                    }
                }
                long delta = world.getLevelData().getSizeOnDisk() - initialSize;
                if (delta != (pass == 0 ? size : 0))
                    throw new AssertionError("wrong size delta " + delta + " / " + size);
                var trace = new TerrainCheck();
                for (var c : chunks) {
                    var loaded = sync.loadChunk(world, c.pos.x, c.pos.z);
                    if (loaded == null
                            || !loaded.isAtLocation(c.pos)
                            || loaded.isTerrainPopulated != c.isTerrainPopulated)
                        throw new AssertionError("missing or stale chunk");
                    trace.state(loaded);
                }
                RegionFileCache.flushCache();
                System.out.println("SAVES " + pass + " " + dt + " " + allocated + " " + size + " "
                        + HexFormat.of().formatHex(md.digest()) + " " + trace.finish());
            }
        } finally {
            world.setWorldTime(old);
        }
    }
}
