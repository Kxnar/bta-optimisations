package dev.kxnar.bta;

import java.util.*;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import net.minecraft.core.world.pos.*;

/**
 * Local provider. The superclass supplies the pinned save, unload and chunk
 * callback ABI. The hot lookup path, work scheduling and tick commit are ours.
 * Keep the actual fastutil map iteration order, including on removal and resize.
 */
public final class StreamProvider extends ChunkProviderThreadedClient {
    public interface Hooks {
        Chunk btaopt$read(ChunkPosc key);
        void btaopt$insert(Chunk c);
        void btaopt$populate(Chunk c);
        void btaopt$persist(Chunk c);
        Set<Map.Entry<ChunkPos,Chunk>> btaopt$sweep(Map<ChunkPos,Chunk> map);
        void btaopt$evicted(int x,int z);
        void btaopt$checked();
    }

    public static boolean supported(Class<?> type) {
        return type==StreamProvider.class || type==ChunkProviderThreadedClient.class;
    }

    private final Thread owner=Thread.currentThread();
    private final Hooks hooks=(Hooks)(Object)this;
    private final Neighbourhood hints=(Neighbourhood)(Object)this;
    private long commits,evictions,loads;
    private volatile Throwable failure;

    public StreamProvider(World world,ChunkLoader storage,ChunkGenerator generator) {
        super(world,storage,generator);
    }

    private Chunk find(ChunkPosc key,boolean test) {
        if (key instanceof ChunkPos pos) {
            Chunk c=hints.btaopt$hit(pos,test);
            if (c!=null) return c;
        }
        if (key.equals(lastQueriedChunkPos)) return lastQueriedChunk;
        Chunk c;
        synchronized (loadedChunks) { c=loadedChunks.get(key); }
        if (c!=null) {
            lastQueriedChunkPos=new ChunkPos(key);
            lastQueriedChunk=c;
            if (!test && !c.isTerrainPopulated) hooks.btaopt$populate(c);
        }
        return c;
    }

    @Override public boolean isChunkLoaded(ChunkPosc key) {
        if (Thread.currentThread()!=owner) {
            synchronized (loadedChunks) { return loadedChunks.containsKey(key); }
        }
        return find(key,true)!=null;
    }

    @Override public Chunk provideChunk(ChunkPosc key,boolean priority) {
        if (Thread.currentThread()!=owner) return super.provideChunk(key,priority);
        Chunk c=find(key,false);
        if (c!=null) return c;
        if (!(world.findingSpawnPoint || isChunkValid(key))) return empty;
        if (!priority && !world.findingSpawnPoint) {
            genThread.queueChunk(key);
            return empty;
        }
        c=hooks.btaopt$read(key);
        hooks.btaopt$insert(c);
        return c;
    }

    // Called only by the dedicated generator. Never hold the request monitor
    // across I/O or while acquiring the prepared-result monitor.
    public boolean ready(ChunkPosc p) {
        synchronized (preparedUndecoratedChunks) { return preparedUndecoratedChunks.containsKey(p); }
    }

    public void generate(ChunkPos key, NoiseWindow cancellation) {
        Chunk chunk=hooks.btaopt$read(key);
        synchronized (preparedUndecoratedChunks) {
            if (cancellation.closed()) return;
            preparedUndecoratedChunks.put(chunk.pos,chunk);
            loads++;
        }
    }

    public void failed(Throwable e) { failure=e; }

    @Override public boolean tick() {
        if (failure!=null) throw new IllegalStateException("Chunk generation failed",failure);
        ++tickCount;
        synchronized (preparedUndecoratedChunks) {
            if (!preparedUndecoratedChunks.isEmpty()) {
                var it=preparedUndecoratedChunks.values().iterator();
                for (int n=0;n<FrameStream.MAX_COLUMNS && it.hasNext();n++) {
                    hooks.btaopt$insert(it.next());
                    it.remove();
                    commits++;
                }
            }
        }
        // A callback may add work for the next tick. Preserve the two sets
        // and their insertion history even across empty waves.
        var pending=positionsToCheckIfCanDecorate;
        var wave=positionsToCheckIfCanDecorateCopy;
        synchronized (pending) {
            synchronized (wave) {
                wave.clear();
                wave.addAll(pending);
                pending.clear();
            }
        }
        synchronized (wave) {
            if (!wave.isEmpty()) {
                for (Chunk c:wave) hooks.btaopt$populate(c);
                wave.clear();
            }
        }
        synchronized (loadedChunks) {
            var it=hooks.btaopt$sweep(loadedChunks).iterator();
            for (int n=0;n<6 && it.hasNext();) {
                var entry=it.next();
                var key=entry.getKey();
                if (isChunkValid(key)) continue;
                Chunk c=entry.getValue();
                hooks.btaopt$persist(c);
                c.onUnload();
                it.remove();
                hooks.btaopt$evicted(key.x,key.z);
                if (lastQueriedChunkPos.equals(key)) {
                    lastQueriedChunkPos=MIN_POS;
                    lastQueriedChunk=empty;
                }
                n++;
                evictions++;
            }
        }
        hooks.btaopt$checked();
        return false;
    }

    @Override public void close() {
        super.close();
        System.out.println("STREAM_PROVIDER ticks="+tickCount+" loads="+loads+
                " commits="+commits+" evictions="+evictions);
    }
}
