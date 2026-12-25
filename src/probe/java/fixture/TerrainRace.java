package fixture;

import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkGeneratorOverworld;
import net.minecraft.core.world.generate.chunk.perlin.overworld.TerrainGeneratorOverworld;

/** Model priority and worker calls on the same generator, without publishing any chunk. */
final class TerrainRace {
    // Generate two copies at the same position, then overwrite every
    // published block array. A third request must still be pristine.
    private static void repeated(Minecraft minecraft, ExecutorService pool, boolean parallel) throws Exception {
        var generator = new ChunkGeneratorOverworld(minecraft.currentWorld);
        var trace = new TerrainCheck();
        for (int i = 0; i < 24; i++) {
            int x = -617 + i * 97, z = 101 - i * 61;
            Chunk left, right;
            if (parallel) {
                var start = new CyclicBarrier(2);
                var a = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return generator.generate(x, z);
                });
                var b = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return generator.generate(x, z);
                });
                left = a.get(10, TimeUnit.SECONDS);
                right = b.get(10, TimeUnit.SECONDS);
            } else {
                left = generator.generate(x, z);
                right = generator.generate(x, z);
            }
            trace.state(left);
            for (int section = 0; section < 16; section++) {
                short[] blocks = left.getSection(section).blocks;
                if (blocks == null) continue;
                if (blocks == right.getSection(section).blocks) throw new AssertionError("shared published section");
                Arrays.fill(blocks, (short) 0);
            }
            Arrays.fill(left.temperature, Double.NaN);
            Arrays.fill(left.humidity, Double.NaN);
            trace.state(right);
            trace.state(generator.generate(x, z));
        }
        trace.state(generator.generate(-617, 101)); // revisit after eviction
        System.out.println("CHECK reuse-73 " + trace.finish());
    }

    static void check(Minecraft minecraft) throws Exception {
        var world = minecraft.currentWorld;
        var serial = new ChunkGeneratorOverworld(world);
        var shared = new ChunkGeneratorOverworld(world);
        var oracle = new TerrainCheck();
        var actual = new TerrainCheck();
        var loader = FabricLoader.getInstance();
        boolean parallel = loader.isModLoaded("btaoptimisations")
                && !loader.isModLoaded("halplibe")
                && Runtime.getRuntime().availableProcessors() >= 4
                && !Boolean.getBoolean("btaopt.lookahead");
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 16; ++i) {
                int x = 1523 - i * 311, z = 819 - i * 207;
                var a = serial.generate(x, z);
                var b = serial.generate(z, x);
                oracle.state(a);
                oracle.state(b);
                if (!parallel) continue;
                var start = new CyclicBarrier(2);
                Future<Chunk> left = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return shared.generate(x, z);
                });
                Future<Chunk> right = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return shared.generate(z, x);
                });
                actual.state(left.get(10, TimeUnit.SECONDS));
                actual.state(right.get(10, TimeUnit.SECONDS));
            }
            String reference = oracle.finish();
            if (parallel && !reference.equals(actual.finish())) throw new AssertionError("shared generator drift");
            System.out.println("CHECK parallel-32 " + reference);
            repeated(minecraft, pool, parallel);

            // Exercise the pinned Java method directly with no mixin on this call.
            // Record how often the single generator's Random interleaves. Never publish it.
            var raw = new TerrainGeneratorOverworld(world);
            double[] density = new double[25 * ((world.getWorldType().getMaxY(world) + 1) / 8 + 1)];
            Arrays.fill(density, 1);
            var a = new Chunk(world, -371, 48);
            var b = new Chunk(world, 48, -371);
            var floorA = raw.generateTerrain(a, density).getSectionBlocks(0);
            var floorB = raw.generateTerrain(b, density).getSectionBlocks(0);
            int drift = 0;
            for (int i = 0; i < 8; i++) {
                var gate = new CyclicBarrier(2);
                Future<short[]> left = pool.submit(() -> {
                    gate.await(5, TimeUnit.SECONDS);
                    return raw.generateTerrain(a, density).getSectionBlocks(0);
                });
                Future<short[]> right = pool.submit(() -> {
                    gate.await(5, TimeUnit.SECONDS);
                    return raw.generateTerrain(b, density).getSectionBlocks(0);
                });
                if (!Arrays.equals(left.get(10, TimeUnit.SECONDS), floorA)) drift++;
                if (!Arrays.equals(right.get(10, TimeUnit.SECONDS), floorB)) drift++;
            }
            System.out.println("AUDIT original shared RNG drift=" + drift + "/16 parallel=" + parallel);
        } finally {
            pool.shutdownNow();
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) throw new AssertionError("terrain test failed to stop");
        }
    }
}
