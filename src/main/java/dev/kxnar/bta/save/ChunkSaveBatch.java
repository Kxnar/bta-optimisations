package dev.kxnar.bta.save;

import dev.kxnar.bta.world.ChunkStreamer;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import net.minecraft.client.render.LoadingScreenRenderer;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.save.LevelStorageClientSP;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import net.minecraft.core.world.chunk.ChunkLoaderRegionAsync;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

/**
 * Only during the final idle wait. The original save thread owns all three FIFOs
 * and keeps the save lock through Java serialization, ordered publication and
 * level accounting. A worker sees a sealed page and its private deflater only.
 */
public final class ChunkSaveBatch {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit") || Boolean.getBoolean("btaopt.traceBatch");
    private static final AtomicReference<Drain> CLOSING = new AtomicReference<>();
    private static final ThreadLocal<ChunkSaveBatch> ACTIVE = new ThreadLocal<>();
    private static final ThreadLocal<World> FINAL_SAVE = new ThreadLocal<>();
    private static Lock lock;
    private static Condition captured;
    private static Map<?, ?> regions;

    public static void registerCache(Map<?, ?> cache) {
        regions = cache;
    }

    // If every remaining request is a miss, can the Java cache accommodate
    // them without flushing and closing any outstanding region stream?
    public static boolean space(int files, int pending) {
        return files >= 0 && pending >= 0 && pending <= LIMIT && files <= 256 - pending;
    }

    private static Queue<Chunk> chunks;
    private static Queue<World> worlds;
    private static Queue<ChunkLoaderRegion> loaders;
    private static final int LIMIT = 3;

    private static final class Drain {
        final World world;
        final byte[][] pages = new byte[LIMIT][];
        int grouped;

        Drain(World world) {
            this.world = world;
        }
    }

    private final Drain drain;

    private ChunkSaveBatch(Drain drain) {
        this.drain = drain;
    }

    private final Entry[] entries = new Entry[LIMIT];
    private int count;
    private Entry current;

    private static final class Entry {
        CompressedChunkPage page;
        File directory;
        LevelData level;
        int x, z;

        void finish() throws IOException {
            if (page == null) return;
            page.complete(level != null);
            if (level != null)
                level.setSizeOnDisk(level.getSizeOnDisk() + RegionFileCache.getSizeDelta(directory, x, z));
        }
    }

    // Before Thread.start(). The worker is the sole reader of these references.
    public static void register(Queue<Chunk> c, Queue<World> w, Queue<ChunkLoaderRegion> l, Lock writerLock) {
        lock = writerLock;
        captured = writerLock.newCondition();
        chunks = c;
        worlds = w;
        loaders = l;
    }

    /** Whether BTA's save thread still has to write this column. The lock is held
     * through each write, so a false answer means the region file is current. */
    public static boolean pending(World world, int x, int z) {
        if (lock == null) return false;
        if (chunks instanceof SaveQueue<?> queue && !queue.mentions(x, z)) return false;
        lock.lock();
        try {
            return chunks instanceof SaveQueue<?> queue ? queue.pending(worlds, world, x, z) : !chunks.isEmpty();
        } finally {
            lock.unlock();
        }
    }

    /** Like {@link #pending} for any world, and never waits. */
    public static boolean mentions(int x, int z) {
        return chunks instanceof SaveQueue<?> queue && queue.mentions(x, z);
    }

    static void signalCaptureDone() {
        if (captured != null) captured.signalAll();
    }

    public static void finalSave(WorldClient world, ProgressListener progress) {
        if ((!Boolean.getBoolean("btaopt.admit") && !WorldCloser.requested(world))
                || FINAL_SAVE.get() != null
                || world.getClass() != WorldClient.class
                || progress == null
                || progress.getClass() != LoadingScreenRenderer.class
                || world.getLevelStorage().getClass() != LevelStorageClientSP.class) {
            world.saveWorldIndirectly(progress);
            return;
        }
        if (lock != null
                && world.getChunkProvider() instanceof ChunkStreamer
                && WorldCloser.requested(world)
                && !Boolean.getBoolean("btaopt.disable.detach")
                && !Boolean.getBoolean("btaopt.disable.sessionOwner")) {
            // The generation worker can read pending saves. Join it before
            // acquiring the writer lock or making the read barrier visible.
            world.close();
            if (lock.tryLock()) {
                try {
                    if (chunks.isEmpty() && WorldCloser.transfer(world, lock, chunks)) return;
                } finally {
                    lock.unlock();
                }
            }
        }
        FINAL_SAVE.set(world);
        boolean menu = WorldCloser.requested(world)
                && !Boolean.getBoolean("btaopt.disable.detach")
                && !Boolean.getBoolean("btaopt.disable.ResidencyMixin")
                && !Boolean.getBoolean("btaopt.disable.GeneratorMixin");
        try {
            world.saveWorldIndirectly(menu ? new SaveProgress(progress, System.nanoTime()) : progress);
        } finally {
            FINAL_SAVE.remove();
        }
    }

    // Only while the main thread has stopped ticking and the previous save is
    // complete. Submit the original eligible chunks as a single lock interval.
    // The progress callbacks and Java's three queues remain in original order.
    public static boolean admit(World world, ChunkProvider provider, boolean immediate, ProgressListener progress) {
        if (!immediate
                || FINAL_SAVE.get() != world
                || !(provider instanceof ChunkStreamer)
                || progress == null
                || progress.getClass() != LoadingScreenRenderer.class && !(progress instanceof SaveProgress)
                || lock == null
                || !lock.tryLock()) {
            if (progress instanceof SaveProgress pending) pending.show();
            return provider.saveChunks(immediate, progress);
        }
        if (!chunks.isEmpty()) {
            lock.unlock();
            if (progress instanceof SaveProgress pending) pending.show();
            return provider.saveChunks(immediate, progress);
        }
        FINAL_SAVE.remove();
        try {
            boolean result = provider.saveChunks(true, progress);
            WorldCloser.admit(world, chunks.size());
            if (AUDIT) System.out.println("AUDIT admitted close chunks=" + chunks.size());
            return result;
        } finally {
            lock.unlock();
        }
    }

    public static boolean await(World world, ChunkLoader loader) {
        if (WorldCloser.requested(world) && lock != null && loader.getClass() == ChunkLoaderRegionAsync.class) {
            if (WorldCloser.detached(world) || WorldCloser.detach(world)) return false;
            // Wait for capture, including a last chunk already removed from the queue.
            // Publication has its own fence, joined on any conflicting storage operation.
            boolean interrupted = false;
            lock.lock();
            try {
                while (!chunks.isEmpty()) {
                    try {
                        captured.await(1L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ex) {
                        interrupted = true;
                    }
                }
                return false;
            } finally {
                lock.unlock();
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        if (!Boolean.getBoolean("btaopt.batch") && !AUDIT) return loader.isSaving();
        var scope = new Drain(world);
        if (loader.getClass() != ChunkLoaderRegionAsync.class
                || world == null
                || world.getClass() != WorldClient.class
                || world.getLevelStorage().getClass() != LevelStorageClientSP.class
                || !CLOSING.compareAndSet(null, scope)) return loader.isSaving();
        try {
            while (loader.isSaving()) {
                try {
                    Thread.sleep(1L);
                } catch (InterruptedException failure) {
                    throw new RuntimeException(failure);
                }
            }
            if (AUDIT) System.out.println("AUDIT grouped close chunks=" + scope.grouped);
            return false;
        } finally {
            CLOSING.set(null);
        }
    }

    private static boolean plain(World world, Chunk chunk) {
        if (chunk == null
                || chunk.getClass() != Chunk.class
                || chunk.world != world
                || !chunk.tileEntityMap.isEmpty()
                || chunk.hasEntities) return false;
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            if (section.getClass() != ChunkSection.class || !section.entities.isEmpty()) return false;
        }
        return true;
    }

    private static boolean next(ChunkLoaderRegion loader, Drain scope, Chunk first, int pending) {
        World world = scope.world;
        if (worlds.peek() != world || loaders.peek() != loader || CLOSING.get() != scope) return false;
        var chunk = chunks.peek();
        if (!plain(world, chunk)) return false;
        if ((first.pos.x >> 5) == (chunk.pos.x >> 5) && (first.pos.z >> 5) == (chunk.pos.z >> 5)) return true;
        // The first check precedes opening any stream. Recheck immediately
        // before consuming another entry under the cache monitor.
        return pending == 0
                || regions != null && Thread.holdsLock(RegionFileCache.class) && space(regions.size(), LIMIT - pending);
    }

    public static void write(ChunkLoaderRegion loader, World world, Chunk first) throws IOException {
        if (WorldCloser.capture(loader, world, first)) return;
        Drain scope = CLOSING.get();
        if (scope == null
                || world != scope.world
                || chunks == null
                || loader.getClass() != ChunkLoaderRegion.class
                || !plain(world, first)
                || !next(loader, scope, first, 0)) {
            loader.saveChunk(world, first);
            return;
        }
        // Cache eviction and close must not replace the file between opening its
        // stream and publishing it. No group can trigger a mid-group flush or tile/entity callbacks.
        synchronized (RegionFileCache.class) {
            var batch = new ChunkSaveBatch(scope);
            ACTIVE.set(batch);
            try {
                Chunk chunk = first;
                for (; ; ) {
                    Entry entry = new Entry();
                    batch.current = entry;
                    batch.entries[batch.count++] = entry;
                    loader.saveChunk(world, chunk);
                    if (entry.level == null || batch.count == LIMIT || !next(loader, scope, first, batch.count)) break;
                    chunk = chunks.remove();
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
        Error fatal = null;
        for (int i = 0; i < count; i++) {
            Entry entry = entries[i];
            try {
                entry.finish();
            } catch (Exception failure) {
                System.getLogger("BTA Optimisations")
                        .log(
                                System.Logger.Level.ERROR,
                                "Exception while attempting to save chunk at " + entry.x + ", " + entry.z,
                                failure);
            } catch (Error problem) {
                if (fatal == null) fatal = problem;
                else fatal.addSuppressed(problem);
            }
        }
        if (fatal != null) throw fatal;
        drain.grouped += count;
    }

    public static DataOutputStream stream(RegionOutput output) {
        ChunkSaveBatch batch = ACTIVE.get();
        if (batch == null || batch.current.page != null) return null;
        int slot = batch.count - 1;
        byte[][] pages = batch.drain.pages;
        if (pages[slot] == null) pages[slot] = new byte[288 * 1024];
        batch.current.page = new CompressedChunkPage(output, pages[slot]);
        return new DataOutputStream(batch.current.page);
    }

    public static int delta(File dir, int x, int z) {
        if (WorldCloser.capturing()) return 0;
        ChunkSaveBatch batch = ACTIVE.get();
        if (batch == null || batch.current.page == null) return RegionFileCache.getSizeDelta(dir, x, z);
        Entry entry = batch.current;
        entry.directory = dir;
        entry.x = x;
        entry.z = z;
        return 0;
    }

    public static void account(LevelData data, long size) {
        if (WorldCloser.account(data)) return;
        ChunkSaveBatch batch = ACTIVE.get();
        if (batch == null || batch.current.directory == null) data.setSizeOnDisk(size);
        else batch.current.level = data;
    }
}
