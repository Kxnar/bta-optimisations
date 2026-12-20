package dev.kxnar.bta;

import java.io.*;
import java.util.concurrent.*;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.save.*;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

/**
 * The live save thread captures the ordinary NBT under BTA's save lock. Only closed
 * byte streams cross the fence. Keep duplicates, writer order and the session check.
 */
public final class FinalWrites {
    public interface Region {
        void btaopt$publish(int x,int z,byte[] encoded);
    }
    private static final ThreadPoolExecutor COMPRESS=new ThreadPoolExecutor(2,2,3,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),task -> {
                var t=new Thread(null,task,"BTA final deflate",0L,false);
                t.setDaemon(true);
                return t;
            });
    static { COMPRESS.allowCoreThreadTimeOut(true); }
    private static final WriteFence FENCE=new WriteFence();
    private static final ThreadLocal<Snapshot> CAPTURE=new ThreadLocal<>();
    private static final ThreadLocal<Snapshot> PUBLISH=new ThreadLocal<>();
    private static final ThreadLocal<World> MENU=new ThreadLocal<>();
    // Accessed only under ChunkLoaderRegionAsync.lockChunksToSave.
    private static World closing;
    private static int remaining;

    public static void menu(World world,Runnable action) {
        await();
        MENU.set(world);
        try { action.run(); }
        finally { MENU.remove(); }
    }

    static boolean requested(World world) { return world!=null && MENU.get()==world; }
    static void admit(World world,int count) {
        if (count>0 && requested(world)) {
            closing=world;
            remaining=count;
        }
    }

    public static void await() { FENCE.await(); }
    public static boolean busy() { return FENCE.busy(); }

    static boolean capture(ChunkLoaderRegion loader,World world,Chunk chunk) {
        if (closing==null) return false;
        if (world!=closing || loader.getClass()!=ChunkLoaderRegion.class) {
            closing=null;
            await();
            return false;
        }
        if (--remaining==0) closing=null;
        var frame=new Snapshot(world.getLevelStorage(),chunk.pos.x,chunk.pos.z);
        CAPTURE.set(frame);
        try {
            loader.saveChunk(world,chunk);
            // BTA catches serialization exceptions internally. Demand positive completion.
            if (!frame.accounted) FENCE.fail(new IOException("Incomplete NBT at "+frame.x+", "+frame.z));
        } catch (Exception error) {
            FENCE.fail(error);
        } finally { CAPTURE.remove(); }
        return true;
    }

    public static DataOutputStream output(File dir,int x,int z) {
        var frame=CAPTURE.get();
        if (frame==null) return RegionFileCache.getChunkOutputStream(dir,x,z);
        if (frame.directory!=null || frame.x!=x || frame.z!=z) throw new IllegalStateException("nested save");
        frame.directory=dir;
        return new DataOutputStream(new BufferedOutputStream(frame,8192));
    }
    public static boolean capturing() { return CAPTURE.get()!=null; }

    static boolean account(LevelData level) {
        var frame=CAPTURE.get();
        if (frame==null) return false;
        if (!frame.sealed || frame.accounted) throw new IllegalStateException("unsealed NBT");
        frame.level=level;
        if (frame.direct==null) {
            // The sole producer can have at most one additional page waiting for admission.
            try { frame.compressed=CompletableFuture.supplyAsync(frame::compress,COMPRESS); }
            catch (RejectedExecutionException busy) { /* compress on the FIFO worker */ }
            FENCE.submit(frame);
        }
        else frame.account();
        frame.accounted=true;
        return true;
    }

    // RegionFile.write catches IOException and silently rejects oversized frames.
    // A successful timestamp write is the final operation in its success path.
    public static void committed(int x,int z) {
        var frame=PUBLISH.get();
        if (frame!=null && (frame.x&31)==x && (frame.z&31)==z) frame.committed=true;
    }

    private static final class Snapshot extends OutputStream implements WriteFence.Write {
        private final LevelStorage storage;
        private final int x,z;
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream(131072);
        private CompletableFuture<byte[]> compressed;
        private File directory;
        private LevelData level;
        private DataOutputStream direct;
        private boolean sealed,accounted,committed;

        Snapshot(LevelStorage storage,int x,int z) {
            this.storage=storage;
            this.x=x;
            this.z=z;
        }

        // Cap each queued page at 256 KiB. On overflow drain older pages and
        // continue into the original compressor without serializing callbacks twice.
        private OutputStream sink(int n) throws IOException {
            if (direct==null && n>262144-bytes.size()) {
                await();
                storage.checkSessionLock();
                direct=RegionFileCache.getChunkOutputStream(directory,x,z);
                bytes.writeTo(direct);
            }
            return direct==null ? bytes : direct;
        }

        @Override public void write(int b) throws IOException { sink(1).write(b); }
        @Override public void write(byte[] b,int off,int len) throws IOException { sink(len).write(b,off,len); }
        @Override public void close() throws IOException {
            if (direct!=null) finish(direct);
            sealed=true;
        }

        private void finish(DataOutputStream out) throws IOException {
            PUBLISH.set(this);
            try { out.close(); }
            finally { PUBLISH.remove(); }
            if (!committed) throw new IOException("Region publication failed at "+directory+" "+x+", "+z);
        }

        private void account() {
            level.setSizeOnDisk(level.getSizeOnDisk()+RegionFileCache.getSizeDelta(directory,x,z));
        }

        private byte[] compress() {
            var packed=new ByteArrayOutputStream(8192);
            try (var out=new RegionOutput(packed)) { bytes.writeTo(out); }
            catch (IOException error) { throw new UncheckedIOException(error); }
            return packed.toByteArray();
        }

        @Override public void publish() throws IOException {
            byte[] encoded=compressed==null ? compress() : compressed.join();
            storage.checkSessionLock();
            synchronized (RegionFileCache.class) {
                var region=RegionFileCache.loadRegionFileFromCoords(directory,x,z);
                PUBLISH.set(this);
                try { ((Region)region).btaopt$publish(x&31,z&31,encoded); }
                finally { PUBLISH.remove(); }
                if (!committed) throw new IOException("Region publication failed at "+directory+" "+x+", "+z);
                account();
            }
        }
    }
}
