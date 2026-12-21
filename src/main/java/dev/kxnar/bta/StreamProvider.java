package dev.kxnar.bta;

import java.util.*;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.provider.BiomeProviderOverworld;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkGeneratorOverworld;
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

    // Mutated only before Thread.start and after join, never during play.
    private Thread owner=Thread.currentThread();
    public boolean owns() { return owner==Thread.currentThread(); }
    void handoff(Thread from,Thread to) {
        if (owner!=from || from.isAlive() && Thread.currentThread()!=from)
            throw new IllegalStateException("Invalid spawn owner");
        owner=to;
    }
    private final Hooks hooks=(Hooks)(Object)this;
    private final Neighbourhood hints=(Neighbourhood)(Object)this;
    private long commits,evictions;
    private volatile long loads;
    private long stagedThrough,staged,visualReads;
    private final Chunk[] incoming=new Chunk[FrameStream.MAX_COLUMNS];
    private static final boolean STAGE=!FrameStream.INSERT && !Boolean.getBoolean("btaopt.disable.columnStage");

    /** Acquire a bounded batch for presentation preparation only. No
     * world access, callback or membership change is permitted here.
     * Publication still follows the provider map's actual order at tick. */
    public void frame() {
        if (!STAGE || stagedThrough==loads || !owns()) return;
        int size=0;
        long start=System.nanoTime();
        synchronized (preparedUndecoratedChunks) {
            long end=loads;
            for (Chunk c:preparedUndecoratedChunks.values()) {
                if (c.world!=world || c.getClass()!=Chunk.class || !(c instanceof ColumnStage.Slot slot)
                        || slot.btaopt$plan()!=null) continue;
                if (size==incoming.length) { end=-1; break; }
                incoming[size++]=c;
            }
            stagedThrough=end;
        }
        try {
            for (int i=0;i<size;i++) {
                Chunk c=incoming[i];
                if (i!=0 && System.nanoTime()-start>=FrameStream.INSERT_NS) {
                    stagedThrough=-1;
                    break;
                }
                SharedLight.accept(c);
                ((ColumnStage.Slot)c).btaopt$plan(new ColumnStage(c.heightMap));
                staged++;
            }
        } finally { Arrays.fill(incoming,0,size,null); }
    }

    /** Only the mesh snapshotter may read staged data. The real 3x3x3
     * section neighbourhood is re-read before publication. */
    public Chunk visual(ChunkPos key) {
        if (!STAGE || !owns()) return null;
        synchronized (preparedUndecoratedChunks) {
            Chunk c=preparedUndecoratedChunks.get(key);
            if (!(c instanceof ColumnStage.Slot slot) || slot.btaopt$plan()==null) return null;
            visualReads++;
            return c;
        }
    }
    private volatile Throwable failure;
    // Cave generation probes the biome of a *loaded* column. Pair its
    // membership test with its own read even if the owner evicts between
    // the two calls. Never touch the owner's two-field cursor or decorate
    // from a worker. Clear the borrow on completion, including a failed job.
    private Chunk generationHit;
    private int backgroundReads;
    private static final boolean FORECAST=!Boolean.getBoolean("btaopt.disable.nearForecast");
    private static final boolean PROFILE=Boolean.getBoolean("btaopt.vkProfile");
    private long nearOffered,priorityReads,priorityNs,priorityHits;

    /** Predict only immutable density for the already selected forced
     * 3x3 neighbourhoods. Never insert a request or touch lastQueriedChunk. */
    public boolean anticipate(int cx,int cz) {
        TerrainAhead a=ahead;
        if (!FORECAST || a==null || !owns() || entry!=25 || world.findingSpawnPoint) return false;
        for (int x=cx-1;x<=cx+1;x++) for (int z=cz-1;z<=cz+1;z++) {
            if (loadedChunks.containsKey(probe.set(x,z))) continue;
            if (!isChunkValid(probe)) continue;
            if (!a.offer(x,z)) return false;
            nearOffered++;
        }
        return true;
    }
    private volatile TerrainAhead ahead;
    private volatile int entry=25;
    private int sx,sz;
    private final ChunkPos probe=new ChunkPos();
    private long clearMeshes;

    /** Extra empty builds must never request a missing neighbour or advance
     * decoration. Check the exact footprint of ChunkCache on the owner. */
    public Chunk loadedForMesh(int x,int z) {
        if (!owns()) return null;
        synchronized (loadedChunks) { return loadedChunks.get(probe.set(x,z)); }
    }

    public boolean rebuildClear(net.minecraft.client.render.terrain.ChunkRenderer renderer,TilePos pos) {
        if (!owns() || world.findingSpawnPoint || renderer.getWorld()!=world) return false;
        int cx=pos.x>>4,cz=pos.z>>4;
        synchronized (loadedChunks) {
            for (int x=cx-1;x<=cx+1;x++) for (int z=cz-1;z<=cz+1;z++) {
                Chunk c=loadedChunks.get(probe.set(x,z));
                if (c==null || !c.isTerrainPopulated || c.getClass()!=Chunk.class || c.world!=world
                        || !c.pos.equals(x,z) || lastQueriedChunkPos.equals(x,z) && lastQueriedChunk!=c) return false;
            }
        }
        ChunkPos key=lastQueriedChunkPos;
        Chunk prior=lastQueriedChunk;
        boolean lit=Chunk.isLit;
        try {
            if (!renderer.rebuild(false)) return false;
            clearMeshes++;
            return true;
        } finally {
            lastQueriedChunkPos=key;
            lastQueriedChunk=prior;
            Chunk.isLit=lit;
        }
    }

    public void beginEntry() {
        if (chunkOver==null || !world.isNewWorld || world.findingSpawnPoint || ahead!=null
                || chunkGenerator.getClass()!=ChunkGeneratorOverworld.class || GpuTerrain.ENABLED
                || world.getBiomeProvider().getClass()!=BiomeProviderOverworld.class
                || Runtime.getRuntime().availableProcessors()<4 || Boolean.getBoolean("btaopt.disable.terrainAhead")
                || BaseTerrain.Layout.read(world,chunkOver.x,chunkOver.z)==null) return;
        ahead=new TerrainAhead(world);
        sx=chunkOver.x-2;
        sz=chunkOver.z-2;
        entry=0;
        refill();
    }

    private void refill() {
        while (entry<25) {
            int x=sx+entry/5,z=sz+entry%5;
            if (!loadedChunks.containsKey(probe.set(x,z)) && !ahead.offer(x,z)) return;
            entry++;
        }
    }

    public void endEntry() {
        if (ahead!=null) {
            entry=25;
            ahead.drain();
        }
    }

    public void idle() {
        TerrainAhead a=ahead;
        if (a!=null && entry==25) a.drain();
    }

    public void offer(ChunkPosc key) {
        TerrainAhead a=ahead;
        if (a!=null && Thread.currentThread()==owner && entry==25) a.offer(key.x(),key.z());
    }

    BaseTerrain.Layers take(Object source,BaseTerrain.Layout layout,Chunk chunk) {
        TerrainAhead a=ahead;
        if (a==null || chunkGenerator!=source) return null;
        var result=a.take(layout,chunk);
        if (owns()) {
            if (entry<25) refill();
            else if (result!=null) priorityHits++;
        }
        return result;
    }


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

    // Match a successful membership test followed by the immediate chunk
    // read. The immutable cache key is copied before the probe is reused.
    Chunk lightColumn(int x,int z) {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("lighting on foreign thread");
        if (lastQueriedChunkPos.equals(x,z)) return lastQueriedChunk;
        return find(probe.set(x,z),true);
    }

    @Override public boolean isChunkLoaded(ChunkPosc key) {
        if (Thread.currentThread()!=owner) {
            synchronized (loadedChunks) {
                Chunk c=loadedChunks.get(key);
                if (Thread.currentThread()==genThread) generationHit=c;
                return c!=null;
            }
        }
        return find(key,true)!=null;
    }

    @Override public Chunk provideChunk(ChunkPosc key,boolean priority) {
        if (Thread.currentThread()!=owner) {
            if (Thread.currentThread()==genThread) {
                backgroundReads++;
                if (generationHit!=null && generationHit.pos.equals(key)) return generationHit;
            }
            synchronized (loadedChunks) {
                Chunk resident=loadedChunks.get(key);
                return resident!=null?resident:empty;
            }
        }
        Chunk c=find(key,false);
        if (c!=null) return c;
        if (!(world.findingSpawnPoint || isChunkValid(key))) return empty;
        if (!priority && !world.findingSpawnPoint) {
            genThread.queueChunk(key);
            return empty;
        }
        long start=PROFILE?System.nanoTime():0;
        c=hooks.btaopt$read(key);
        if (ahead!=null && entry==25 && FORECAST) ahead.discard(key.x(),key.z());
        if (PROFILE) {
            priorityReads++;
            priorityNs+=System.nanoTime()-start;
        }
        hooks.btaopt$insert(c);
        return c;
    }

    // Called only by the dedicated generator. Never hold the request monitor
    // across I/O or while acquiring the prepared-result monitor.
    public boolean ready(ChunkPosc p) {
        synchronized (preparedUndecoratedChunks) { return preparedUndecoratedChunks.containsKey(p); }
    }

    public void generate(ChunkPos key, NoiseWindow cancellation) {
        Chunk chunk;
        try { chunk=hooks.btaopt$read(key); }
        finally { generationHit=null; }
        TerrainAhead a=ahead;
        if (a!=null) a.discard(key.x,key.z);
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
        if (owns()) dev.kxnar.bta.mesh.MeshBatch.owner().reset();
        super.close();
        if (ahead!=null) {
            ahead.close();
            ahead=null;
        }
        if (world.getLightingEngine() instanceof LocalLighting light) System.out.println(light.stats());
        if (Boolean.getBoolean("btaopt.vkProfile")) System.out.println(Veins.stats());
        System.out.println("PRIORITY_FORECAST probes="+nearOffered+" hits="+priorityHits+
                " reads="+priorityReads+" nanos="+priorityNs);
        System.out.println("COLUMN_STAGE staged="+staged+" mesh_reads="+visualReads+" "+ColumnStage.stats());
        System.out.println("STREAM_PROVIDER ticks="+tickCount+" loads="+loads+
                " commits="+commits+" evictions="+evictions+" background_reads="+backgroundReads+" clear_meshes="+clearMeshes);
    }
}
