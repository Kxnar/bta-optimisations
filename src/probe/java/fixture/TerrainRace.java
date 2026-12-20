package fixture;

import java.util.*;
import java.util.concurrent.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.perlin.overworld.*;

/** Model priority and worker calls on the same generator, without publishing any chunk. */
final class TerrainRace {
    static void check(Minecraft mc) throws Exception {
        var world=mc.currentWorld;
        var serial=new ChunkGeneratorOverworld(world);
        var shared=new ChunkGeneratorOverworld(world);
        var oracle=new TerrainCheck();
        var actual=new TerrainCheck();
        var loader=FabricLoader.getInstance();
        boolean parallel=loader.isModLoaded("btaoptimisations") && !loader.isModLoaded("halplibe")
                && Runtime.getRuntime().availableProcessors()>=4 && !Boolean.getBoolean("btaopt.lookahead");
        var pool=Executors.newFixedThreadPool(2);
        try {
            for (int i=0; i<16; ++i) {
                int x=1523-i*311,z=819-i*207;
                var a=serial.generate(x,z);
                var b=serial.generate(z,x);
                oracle.state(a);
                oracle.state(b);
                if (!parallel) continue;
                var start=new CyclicBarrier(2);
                Future<Chunk> left=pool.submit(()->{start.await(5,TimeUnit.SECONDS);return shared.generate(x,z);});
                Future<Chunk> right=pool.submit(()->{start.await(5,TimeUnit.SECONDS);return shared.generate(z,x);});
                actual.state(left.get(10,TimeUnit.SECONDS));
                actual.state(right.get(10,TimeUnit.SECONDS));
            }
            String reference=oracle.finish();
            if (parallel && !reference.equals(actual.finish())) throw new AssertionError("shared generator drift");
            System.out.println("CHECK parallel-32 "+reference);

            // Exercise the pinned Java method directly with no mixin on this call.
            // Record how often the single generator's Random interleaves. Never publish it.
            var raw=new TerrainGeneratorOverworld(world);
            double[] density=new double[25*((world.getWorldType().getMaxY(world)+1)/8+1)];
            Arrays.fill(density,1);
            var a=new Chunk(world,-371,48);
            var b=new Chunk(world,48,-371);
            var floorA=raw.generateTerrain(a,density).getSectionBlocks(0);
            var floorB=raw.generateTerrain(b,density).getSectionBlocks(0);
            int drift=0;
            for (int i=0;i<8;i++) {
                var gate=new CyclicBarrier(2);
                Future<short[]> left=pool.submit(()->{gate.await(5,TimeUnit.SECONDS);return raw.generateTerrain(a,density).getSectionBlocks(0);});
                Future<short[]> right=pool.submit(()->{gate.await(5,TimeUnit.SECONDS);return raw.generateTerrain(b,density).getSectionBlocks(0);});
                if (!Arrays.equals(left.get(10,TimeUnit.SECONDS),floorA)) drift++;
                if (!Arrays.equals(right.get(10,TimeUnit.SECONDS),floorB)) drift++;
            }
            System.out.println("AUDIT original shared RNG drift="+drift+"/16 parallel="+parallel);
        } finally {
            pool.shutdownNow();
            if (!pool.awaitTermination(10,TimeUnit.SECONDS)) throw new AssertionError("terrain test failed to stop");
        }
    }
}
