package dev.kxnar.bta;

import java.io.*;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.save.LevelStorageClientSP;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

/**
 * Only during the final idle wait. The original save thread owns all three FIFOs
 * and keeps the save lock through Java serialization, ordered publication and
 * level accounting. A worker sees a sealed page and its private deflater only.
 */
public final class SaveBatch {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit") || Boolean.getBoolean("btaopt.traceBatch");
    private static final AtomicReference<Drain> CLOSING = new AtomicReference<>();
    private static final ThreadLocal<SaveBatch> ACTIVE = new ThreadLocal<>();
    private static Queue<Chunk> chunks;
    private static Queue<World> worlds;
    private static Queue<ChunkLoaderRegion> loaders;
    private static final int LIMIT = 3;
    private static final class Drain {
        final World world;
        final byte[][] pages = new byte[LIMIT][];
        int grouped;
        Drain(World world) { this.world=world; }
    }
    private final Drain drain;
    private SaveBatch(Drain drain) { this.drain=drain; }
    private final Entry[] entries = new Entry[LIMIT];
    private int count;
    private Entry current;

    private static final class Entry {
        CompressionPage page;
        File directory;
        LevelData level;
        int x,z;
        void finish() throws IOException {
            if (page == null) return;
            page.complete(level != null);
            if (level != null)
                level.setSizeOnDisk(level.getSizeOnDisk()+RegionFileCache.getSizeDelta(directory,x,z));
        }
    }

    // Before Thread.start(). The worker is the sole reader of these references.
    public static void register(Queue<Chunk> c, Queue<World> w, Queue<ChunkLoaderRegion> l) {
        chunks=c;
        worlds=w;
        loaders=l;
    }

    public static boolean await(World world, ChunkLoader loader) {
        var scope=new Drain(world);
        if (loader.getClass()!=ChunkLoaderRegionAsync.class || world==null ||
                world.getClass()!=WorldClient.class || world.getLevelStorage().getClass()!=LevelStorageClientSP.class
                || !CLOSING.compareAndSet(null,scope)) return loader.isSaving();
        try {
            while (loader.isSaving()) {
                try { Thread.sleep(1L); }
                catch (InterruptedException failure) { throw new RuntimeException(failure); }
            }
            if (AUDIT) System.out.println("AUDIT grouped close chunks="+scope.grouped);
            return false;
        } finally { CLOSING.set(null); }
    }

    private static boolean plain(World world, Chunk chunk) {
        if (chunk==null || chunk.getClass()!=Chunk.class || chunk.world!=world
                || !chunk.tileEntityMap.isEmpty() || chunk.hasEntities) return false;
        for (int i=0; i<16; i++) {
            var section = chunk.getSection(i);
            if (section.getClass()!=ChunkSection.class || !section.entities.isEmpty()) return false;
        }
        return true;
    }

    private static boolean next(ChunkLoaderRegion loader, Drain scope, Chunk first) {
        World world=scope.world;
        if (worlds.peek()!=world || loaders.peek()!=loader || CLOSING.get()!=scope) return false;
        var c = chunks.peek();
        return c!=null && (first.pos.x>>5)==(c.pos.x>>5) && (first.pos.z>>5)==(c.pos.z>>5)
                && plain(world,c);
    }

    public static void write(ChunkLoaderRegion loader, World world, Chunk first) throws IOException {
        Drain scope=CLOSING.get();
        if (scope==null || world!=scope.world || chunks==null || loader.getClass()!=ChunkLoaderRegion.class
                || !plain(world,first) || !next(loader,scope,first)) {
            loader.saveChunk(world,first);
            return;
        }
        // Cache eviction and close must not replace the file between opening its
        // stream and publishing it. Each group touches one file and no tile/entity callbacks.
        synchronized (RegionFileCache.class) {
            var batch = new SaveBatch(scope);
            ACTIVE.set(batch);
            try {
                Chunk chunk = first;
                for (;;) {
                    Entry entry = new Entry();
                    batch.current=entry;
                    batch.entries[batch.count++]=entry;
                    loader.saveChunk(world,chunk);
                    if (entry.level==null || batch.count==LIMIT || !next(loader,scope,first)) break;
                    chunk=chunks.remove();
                    worlds.remove();
                    loaders.remove();
                }
            } finally {
                ACTIVE.remove();
                batch.publish();
            }
        }
    }

    private void publish() {
        Error fatal=null;
        for (int i=0;i<count;i++) {
            Entry e=entries[i];
            try { e.finish(); }
            catch (Exception failure) {
                System.getLogger("BTA Optimisations").log(System.Logger.Level.ERROR,
                        "Exception while attempting to save chunk at "+e.x+", "+e.z,failure);
            } catch (Error problem) {
                if (fatal==null) fatal=problem;
                else fatal.addSuppressed(problem);
            }
        }
        if (fatal!=null) throw fatal;
        drain.grouped+=count;
    }

    public static DataOutputStream stream(RegionOutput output) {
        SaveBatch batch=ACTIVE.get();
        if (batch==null || batch.current.page!=null) return null;
        int slot=batch.count-1;
        byte[][] pages=batch.drain.pages;
        if (pages[slot]==null) pages[slot]=new byte[288*1024];
        batch.current.page=new CompressionPage(output,pages[slot]);
        return new DataOutputStream(batch.current.page);
    }

    public static int delta(File dir,int x,int z) {
        SaveBatch batch=ACTIVE.get();
        if (batch==null || batch.current.page==null) return RegionFileCache.getSizeDelta(dir,x,z);
        Entry entry=batch.current;
        entry.directory=dir;
        entry.x=x;
        entry.z=z;
        return 0;
    }

    public static void account(LevelData data,long size) {
        SaveBatch batch=ACTIVE.get();
        if (batch==null || batch.current.directory==null) data.setSizeOnDisk(size);
        else batch.current.level=data;
    }
}
