package dev.kxnar.bta;

import java.io.File;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.ChunkPos;

/** Speculate on disk bytes only. The owner still issues every probe, load and light update. */
public final class SpawnReads implements AutoCloseable {
    private static final ThreadLocal<SpawnReads> ACTIVE=new ThreadLocal<>();
    private final World world;
    private final RegionReadAhead sectors=new RegionReadAhead();

    private SpawnReads(World world) { this.world=world; }

    public static SpawnReads begin(WorldClient world) {
        if (world==null || world.getClass()!=WorldClient.class || world.isNewWorld
                || world.getChunkProvider().getClass()!=ChunkProviderThreadedClient.class || ACTIVE.get()!=null
                || Runtime.getRuntime().availableProcessors()<4 || Boolean.getBoolean("btaopt.disable.spawnReads"))
            return null;
        SpawnReads scope=new SpawnReads(world);
        ACTIVE.set(scope);
        return scope;
    }

    public static void forecast(World world,File dir,int x,int z,RegionInput.Source actual) {
        var scope=ACTIVE.get();
        if (scope!=null && scope.world==world)
            scope.sectors.advance(dir,x,z,actual,new ChunkPos(x,z+1));
    }

    @Override public void close() {
        ACTIVE.remove();
        sectors.close();
    }
}
