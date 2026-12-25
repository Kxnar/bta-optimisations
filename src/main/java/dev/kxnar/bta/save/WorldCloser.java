package dev.kxnar.bta.save;

import dev.kxnar.bta.pacing.TickSlicer;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.save.LevelStorageClientSP;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.LevelStorage;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

/**
 * The live save thread captures the ordinary NBT under BTA's save lock. Only closed
 * byte streams cross the fence. Keep duplicates, writer order and the session check.
 */
public final class WorldCloser {
    public interface Region {
        void btaopt$publish(int x, int z, byte[] encoded);
    }

    private static final int MAX_PAGE = 262144;
    private static final ThreadPoolExecutor COMPRESS =
            new ThreadPoolExecutor(2, 2, 3, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                var t = new Thread(null, task, "BTA final deflate", 0L, false);
                t.setDaemon(true);
                return t;
            });

    static {
        COMPRESS.allowCoreThreadTimeOut(true);
    }

    private static final WriteFence FENCE = new WriteFence();
    private static final ThreadLocal<Snapshot> CAPTURE = new ThreadLocal<>();
    private static final ThreadLocal<Snapshot> PUBLISH = new ThreadLocal<>();
    private static final ThreadLocal<World> MENU = new ThreadLocal<>();
    private static final ThreadLocal<byte[]> SCRATCH = ThreadLocal.withInitial(() -> new byte[MAX_PAGE]);
    // Accessed only under ChunkLoaderRegionAsync.lockChunksToSave.
    private static World closing;
    // Admission runs under the pinned async loader's lock. The owner keeps the
    // entire session intact until the last capture returns, even on failure.
    private static volatile Closing pending;
    private static final ThreadLocal<Closing> ADMITTED = new ThreadLocal<>();

    private static final class Closing {
        final Thread owner = Thread.currentThread();
        final World world;
        final MetadataReceipt receipt = METADATA.get();
        final CountDownLatch captured = new CountDownLatch(1);

        Closing(World world) {
            this.world = world;
        }
    }

    private static Closing writing;
    private static final ThreadLocal<Closing> SESSION = new ThreadLocal<>();

    // There is at most one detached local world. The game thread has stopped
    // its ticks and generator and holds the empty save queue lock. The next
    // opener cannot pass pending until the last capture and force are done.
    static boolean transfer(World world, Lock lock, Queue<Chunk> queue) {
        if (METADATA.get() == null || pending != null || closing != null || writing != null) return false;
        Closing session = new Closing(world);
        Thread worker = new Thread(null, () -> saveSession(session, lock, queue), "BTA closing world", 0, false);
        worker.setDaemon(false);
        pending = session;
        try {
            worker.start();
        } catch (RuntimeException unavailable) {
            pending = null;
            return false;
        }
        return true;
    }

    private static void saveSession(Closing session, Lock lock, Queue<Chunk> queue) {
        SESSION.set(session);
        METADATA.set(session.receipt);
        lock.lock();
        try {
            if (!queue.isEmpty()) throw new IllegalStateException("save queue changed during session transfer");
            // Reenter the pinned save lock when each eligible chunk is
            // appended. Metadata, player NBT, eligibility and FIFO admission
            // now belong to the same exclusive session as chunk capture.
            session.world.saveWorldIndirectly(null);
        } catch (Throwable thrown) {
            FENCE.fail(thrown);
        } finally {
            try {
                writing = session;
                remaining = queue.size();
                if (remaining == 0) completed();
                else closing = session.world;
                System.out.println("CLOSE_SESSION background=true chunks=" + remaining);
            } finally {
                lock.unlock();
                METADATA.remove();
                SESSION.remove();
            }
        }
    }

    private static final ThreadLocal<MetadataReceipt> METADATA = new ThreadLocal<>();
    private static volatile long lastForced;

    public static long lastForced() {
        return lastForced;
    }

    static void forced(long when) {
        lastForced = when;
    }

    public static boolean rename(File source, File target) {
        boolean ok = source.renameTo(target);
        var receipt = METADATA.get();
        if (receipt != null) receipt.renamed(target, ok);
        return ok;
    }

    private static int remaining;

    public static void menu(World world, Runnable action) {
        await();
        lastForced = 0;
        MENU.set(world);
        if (world != null
                && world.getClass() == WorldClient.class
                && world.getLevelStorage().getClass() == LevelStorageClientSP.class
                && System.getProperty("os.name").equals("Linux"))
            METADATA.set(new MetadataReceipt(world.getLevelStorage(), world.players.size()));
        try {
            action.run();
        } finally {
            MENU.remove();
            ADMITTED.remove();
            METADATA.remove();
        }
    }

    static boolean requested(World world) {
        return world != null && MENU.get() == world;
    }

    static void admit(World world, int count) {
        if (count > 0 && requested(world)) {
            closing = world;
            remaining = count;
            if (!Boolean.getBoolean("btaopt.disable.detach")
                    && !Boolean.getBoolean("btaopt.disable.ResidencyMixin")
                    && !Boolean.getBoolean("btaopt.disable.GeneratorMixin")) {
                writing = new Closing(world);
                ADMITTED.set(writing);
            }
        }
    }

    static boolean detach(World world) {
        Closing scope = ADMITTED.get();
        if (scope == null || scope.world != world) return false;
        // Stop and join the generator before installing the read barrier. An
        // in-flight region read must never wait for its own join.
        world.close();
        pending = scope;
        return true;
    }

    public static boolean detached(World world) {
        Closing scope = pending;
        return scope != null && scope.world == world && requested(world);
    }

    // World.onUnload calls updateEntities, releases skins and invokes listeners.
    // Keep all of those callbacks on the owning game thread, after serialization.
    public static void poll() {
        Closing scope = pending;
        if (scope == null
                || scope.captured.getCount() != 0
                || scope.owner != TickSlicer.logicalThread()
                || requested(scope.world)) return;
        pending = null;
        try {
            scope.world.getChunkProvider().unloadAllChunks();
            scope.world.onUnload();
        } catch (Throwable failure) {
            FENCE.fail(failure);
            throw failure;
        }
    }

    public static void await() {
        Closing scope = pending;
        if (scope != null && SESSION.get() == scope) return;
        if (scope != null && CAPTURE.get() == null) {
            boolean interrupted = false;
            for (; ; ) {
                try {
                    scope.captured.await();
                    break;
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
            try {
                poll();
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        FENCE.await();
    }

    public static boolean busy() {
        Closing scope = pending;
        return scope != null && scope.captured.getCount() != 0 || FENCE.busy();
    }

    private static void completed() {
        if (writing != null) {
            // The last producer is still under the BTA save lock. Submit the
            // flush before waking an opener, even if other writes failed.
            try {
                if (writing.receipt != null) FENCE.submit(writing.receipt);
            } catch (Throwable thrown) {
                FENCE.fail(thrown);
            } finally {
                writing.captured.countDown();
                writing = null;
            }
        }
        ChunkSaveBatch.signalCaptureDone();
    }

    static boolean capture(ChunkLoaderRegion loader, World world, Chunk chunk) {
        if (closing == null) return false;
        if (world != closing || loader.getClass() != ChunkLoaderRegion.class) {
            closing = null;
            FENCE.fail(new IOException("Final save queue changed owner"));
            completed();
            await();
            return false;
        }
        boolean last = --remaining == 0;
        if (last) closing = null;
        var frame = new Snapshot(world.getLevelStorage(), chunk.pos.x, chunk.pos.z, SCRATCH.get());
        CAPTURE.set(frame);
        try {
            loader.saveChunk(world, chunk);
            // BTA catches serialization exceptions internally. Demand positive completion.
            if (!frame.accounted) FENCE.fail(new IOException("Incomplete NBT at " + frame.x + ", " + frame.z));
        } catch (Exception error) {
            FENCE.fail(error);
        } finally {
            CAPTURE.remove();
            if (last) completed();
        }
        return true;
    }

    public static DataOutputStream output(File dir, int x, int z) {
        var frame = CAPTURE.get();
        if (frame == null) return RegionFileCache.getChunkOutputStream(dir, x, z);
        if (frame.directory != null || frame.x != x || frame.z != z) throw new IllegalStateException("nested save");
        frame.directory = dir;
        if (writing != null && writing.receipt != null) writing.receipt.region(dir, x, z);
        return new DataOutputStream(frame);
    }

    public static boolean capturing() {
        return CAPTURE.get() != null;
    }

    static boolean account(LevelData level) {
        var frame = CAPTURE.get();
        if (frame == null) return false;
        if (!frame.sealed || frame.accounted) throw new IllegalStateException("unsealed NBT");
        frame.level = level;
        if (frame.direct == null) {
            // The sole producer can have at most one additional page waiting for admission.
            try {
                frame.compressed = CompletableFuture.supplyAsync(frame::compress, COMPRESS);
            } catch (RejectedExecutionException busy) {
                /* compress on the FIFO worker */
            }
            FENCE.submit(frame);
        } else frame.account();
        frame.accounted = true;
        return true;
    }

    // RegionFile.write catches IOException and silently rejects oversized frames.
    // A successful timestamp write is the final operation in its success path.
    public static void committed(int x, int z) {
        var frame = PUBLISH.get();
        if (frame != null && (frame.x & 31) == x && (frame.z & 31) == z) frame.committed = true;
    }

    private static final class Snapshot extends OutputStream implements WriteFence.Write {
        private final LevelStorage storage;
        private final int x, z;
        private byte[] scratch;
        private int count;
        private byte[] payload;
        private CompletableFuture<byte[]> compressed;
        private File directory;
        private LevelData level;
        private DataOutputStream direct;
        private boolean sealed, accounted, committed;

        Snapshot(LevelStorage storage, int x, int z, byte[] scratch) {
            this.storage = storage;
            this.x = x;
            this.z = z;
            this.scratch = scratch;
        }

        // Cap each queued page at 256 KiB. On overflow drain older pages and
        // continue into the original compressor without serializing callbacks twice.
        private void spill() throws IOException {
            await();
            storage.checkSessionLock();
            direct = RegionFileCache.getChunkOutputStream(directory, x, z);
            if (count > 0) direct.write(scratch, 0, count);
            scratch = null;
            count = 0;
        }

        @Override
        public void write(int b) throws IOException {
            if (direct == null) {
                if (count < MAX_PAGE) {
                    scratch[count++] = (byte) b;
                    return;
                }
                spill();
            }
            direct.write(b);
        }

        @Override
        public void write(byte[] bytes, int off, int len) throws IOException {
            if (len <= 0) return;
            if (direct == null) {
                if (len <= MAX_PAGE - count) {
                    System.arraycopy(bytes, off, scratch, count, len);
                    count += len;
                    return;
                }
                spill();
            }
            direct.write(bytes, off, len);
        }

        @Override
        public void close() throws IOException {
            if (direct != null) finish(direct);
            else if (!sealed) {
                payload = Arrays.copyOf(scratch, count);
                scratch = null;
            }
            sealed = true;
        }

        private void finish(DataOutputStream out) throws IOException {
            PUBLISH.set(this);
            try {
                out.close();
            } finally {
                PUBLISH.remove();
            }
            if (!committed) throw new IOException("Region publication failed at " + directory + " " + x + ", " + z);
        }

        private void account() {
            level.setSizeOnDisk(level.getSizeOnDisk() + RegionFileCache.getSizeDelta(directory, x, z));
        }

        private byte[] compress() {
            var packed = new ByteArrayOutputStream(8192);
            try (var out = new RegionOutput(packed)) {
                out.write(payload, 0, payload.length);
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
            return packed.toByteArray();
        }

        @Override
        public void publish() throws IOException {
            byte[] encoded = compressed == null ? compress() : compressed.join();
            storage.checkSessionLock();
            synchronized (RegionFileCache.class) {
                var region = RegionFileCache.loadRegionFileFromCoords(directory, x, z);
                PUBLISH.set(this);
                try {
                    ((Region) region).btaopt$publish(x & 31, z & 31, encoded);
                } finally {
                    PUBLISH.remove();
                }
                if (!committed) throw new IOException("Region publication failed at " + directory + " " + x + ", " + z);
                account();
            }
        }
    }
}
