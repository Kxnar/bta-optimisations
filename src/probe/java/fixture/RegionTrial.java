package fixture;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkGeneratorOverworld;
import net.minecraft.core.world.pos.ChunkPos;

/** Real FIFO and real NBT loader over a disposable region copy. No generated substitutes. */
final class RegionTrial {
    private static final int COUNT = 192;
    private static final Pattern NAME = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mcr");

    private static List<ChunkPos> positions(Path root) throws IOException {
        var keys = new ArrayList<ChunkPos>();
        try (var files = Files.list(root.resolve("region"))) {
            for (var file : files.sorted().toList()) {
                Matcher name = NAME.matcher(file.getFileName().toString());
                if (!name.matches()) continue;
                int x = Integer.parseInt(name.group(1)) * 32, z = Integer.parseInt(name.group(2)) * 32;
                try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                    for (int slot = 0; slot < 1024; slot++)
                        if (in.readInt() != 0) keys.add(new ChunkPos(x + (slot & 31), z + (slot >> 5)));
                }
            }
        }
        if (keys.size() < COUNT) throw new AssertionError("insufficient region fixture");
        return keys.subList(0, COUNT);
    }

    @SuppressWarnings("unchecked")
    static void run(Minecraft minecraft) throws Exception {
        var root = Path.of("region-replay");
        var keys = positions(root);
        World w = minecraft.currentWorld;
        var loader = new ChunkLoaderRegion(root.toFile()) {
            @Override
            public Chunk loadChunk(World world, int x, int z) throws IOException {
                var loaded = super.loadChunk(world, x, z);
                if (loaded == null || !loaded.isAtLocation(x, z)) throw new AssertionError("failed saved chunk read");
                return loaded;
            }
        };
        var local = new ChunkProviderThreadedClient(minecraft.currentWorld, loader, new ChunkGeneratorOverworld(w));
        var worker = (ChunkProviderThreaded.ChunkGenThread) Scenario.field(local, "genThread");
        var pending = (Map<ChunkPos, Chunk>) Scenario.field(local, "preparedUndecoratedChunks");
        var queue = (List<?>) Scenario.field(worker, "chunkQueueSet");
        String expected = null;
        try {
            for (int pass = 0; pass < 4; pass++) {
                long start = System.nanoTime(), deadline = start + TimeUnit.SECONDS.toNanos(20);
                for (var pos : keys) worker.queueChunk(pos);
                for (; ; ) {
                    if (!worker.isAlive() || System.nanoTime() >= deadline)
                        throw new AssertionError("region queue timeout");
                    synchronized (pending) {
                        if (pending.size() == keys.size() && worker.getState() == Thread.State.TIMED_WAITING) break;
                    }
                    Thread.sleep(1);
                }
                long dt = System.nanoTime() - start;
                synchronized (queue) {
                    if (!queue.isEmpty()) throw new AssertionError("region backlog");
                }
                var trace = new TerrainCheck();
                synchronized (pending) {
                    for (var pos : keys) {
                        var chunk = pending.get(pos);
                        if (chunk == null || !chunk.isAtLocation(pos)) throw new AssertionError("unknown chunk");
                        trace.state(chunk);
                    }
                    pending.clear();
                }
                String result = trace.finish();
                if (expected == null) expected = result;
                if (!expected.equals(result)) throw new AssertionError("changed saved data");
                System.out.println("REGIONS " + pass + " " + dt + " " + result);
            }
        } finally {
            local.close();
        }
    }
}
