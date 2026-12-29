package dev.kxnar.bta.save;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.world.ChunkStreamer;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.render.LoadingScreenRenderer;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.save.LevelStorageClientSP;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import net.minecraft.core.world.chunk.ChunkLoaderRegionAsync;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

/**
 * Shows the title screen before the world that was left is saved.
 *
 * <p>BTA saves the world, waits until its save thread has written the last chunk, unloads the world, and then
 * shows the title screen. Here it goes on right away, and the rest happens in the background:
 *
 * <ol>
 *   <li>The thread "BTA closing world" saves the level, the player and the dimension, and queues all changed
 *       chunks for BTA's save thread. If it cannot be used, the game thread does so
 *       ({@link #saveChunks}), which is still much faster than writing them.
 *   <li>BTA's save thread turns each chunk into a {@link ChunkSnapshot}.
 *   <li>The game thread unloads the world once the last chunk is a snapshot ({@link #unloadWhenCaptured}),
 *       because that calls code of blocks, entities and other mods.
 *   <li>{@link BackgroundWrites} writes the snapshots in the order of the queue, and at last has the system put
 *       every file on the disk ({@link WrittenFiles}).
 * </ol>
 *
 * <p>Everything that reads or changes a save has to call {@link #await} first. {@code BackgroundSaveMixin} does that in all
 * places where BTA uses one. If a write fails, every later {@code await} throws, so that no save is touched again until the
 * game is restarted.
 */
public final class WorldCloser {
    private static final boolean IN_BACKGROUND = !Boolean.getBoolean("btaopt.disable.detach");

    static final BackgroundWrites WRITES = new BackgroundWrites();

    /** A world that the player has left, until all its chunks are snapshots. */
    private static final class Session {
        final World world;
        final Thread gameThread = Thread.currentThread();
        final WrittenFiles files = FILES.get();
        final CountDownLatch captured = new CountDownLatch(1);

        Session(World world) {
            this.world = world;
        }
    }

    // For the game thread, while changeWorld takes it to the title screen.

    private static final ThreadLocal<World> LEAVING = new ThreadLocal<>();
    /** The world that is saved for the last time, until {@link #saveChunks} gets to its chunks. */
    private static final ThreadLocal<World> LAST_SAVE = new ThreadLocal<>();
    /** Set by {@link #saveChunks}. */
    private static final ThreadLocal<Session> QUEUED = new ThreadLocal<>();

    // For the thread that saves the level and the player.

    /** The files it writes. Null where these cannot be forced to the disk. */
    private static final ThreadLocal<WrittenFiles> FILES = new ThreadLocal<>();
    /** What the thread "BTA closing world" works on. */
    private static final ThreadLocal<Session> SAVING = new ThreadLocal<>();

    /** The world that is still being saved after the title screen has appeared, or null. */
    private static volatile Session detached;

    // Hold the lock of BTA's save thread to use these.

    /** The world whose chunks are to become snapshots, and how many of them are left. */
    private static World capturedWorld;

    private static int chunksLeft;
    private static Session capturedSession;

    private WorldCloser() {}

    // ---- Leaving the world, on the game thread.

    /** Runs {@code changeWorld}, which leaves the given world for the title screen. */
    public static void leave(World world, Runnable changeWorld) {
        await();
        LEAVING.set(world);
        if (world != null
                && world.getClass() == WorldClient.class
                && world.getLevelStorage().getClass() == LevelStorageClientSP.class
                && System.getProperty("os.name").equals("Linux"))
            FILES.set(new WrittenFiles(world.getLevelStorage(), world.players.size()));
        try {
            changeWorld.run();
        } finally {
            LEAVING.remove();
            QUEUED.remove();
            FILES.remove();
        }
    }

    private static boolean isLeaving(World world) {
        return world != null && LEAVING.get() == world;
    }

    /** Instead of BTA saving a world that it is about to close. */
    public static void save(WorldClient world, ProgressListener progress) {
        SaveThread.checkFailure();
        if (!isLeaving(world)
                || LAST_SAVE.get() != null
                || world.getClass() != WorldClient.class
                || progress == null
                || progress.getClass() != LoadingScreenRenderer.class
                || world.getLevelStorage().getClass() != LevelStorageClientSP.class) {
            world.saveWorldIndirectly(progress);
            return;
        }
        if (IN_BACKGROUND && SaveThread.isKnown() && world.getChunkProvider() instanceof ChunkStreamer) {
            // Our workers look at the queue of the save thread. They have to be done before we take its lock.
            world.close();
            if (SaveThread.lockIfIdle()) {
                try {
                    if (startSaving(world)) return;
                } finally {
                    SaveThread.unlock();
                }
            }
        }
        LAST_SAVE.set(world);
        try {
            world.saveWorldIndirectly(IN_BACKGROUND ? new SaveProgress(progress, System.nanoTime()) : progress);
        } finally {
            LAST_SAVE.remove();
        }
    }

    /** Starts "BTA closing world". It waits until the caller releases the lock of the save thread. */
    private static boolean startSaving(World world) {
        if (FILES.get() == null || detached != null || capturedWorld != null || capturedSession != null) return false;
        var session = new Session(world);
        var thread = new Thread(null, () -> saveInBackground(session), "BTA closing world", 0, false);
        thread.setDaemon(false);
        detached = session;
        try {
            thread.start();
        } catch (RuntimeException unavailable) {
            detached = null;
            return false;
        }
        return true;
    }

    private static void saveInBackground(Session session) {
        SAVING.set(session);
        FILES.set(session.files);
        // While we hold this, the save thread cannot start with the first chunks before the last ones are in the queue.
        SaveThread.lock();
        try {
            if (SaveThread.queued() != 0) throw new IllegalStateException("Another world is being saved");
            session.world.saveWorldIndirectly(null);
        } catch (Throwable failure) {
            WRITES.fail(failure);
        } finally {
            try {
                expect(session.world, SaveThread.queued(), session);
            } finally {
                SaveThread.unlock();
                FILES.remove();
                SAVING.remove();
            }
        }
    }

    /**
     * Instead of BTA saving the chunks of a world. If it is for the last time and the save thread has nothing
     * else to do, that thread gets all chunks at once, and makes snapshots of them.
     */
    public static boolean saveChunks(
            World world, ChunkProvider provider, boolean immediate, ProgressListener progress) {
        SaveThread.checkFailure();
        boolean last = immediate
                && LAST_SAVE.get() == world
                && provider instanceof ChunkStreamer
                && progress != null
                && (progress.getClass() == LoadingScreenRenderer.class || progress instanceof SaveProgress);
        if (!last || !SaveThread.lockIfIdle()) {
            if (progress instanceof SaveProgress hidden) hidden.show();
            return provider.saveChunks(immediate, progress);
        }
        LAST_SAVE.remove();
        try {
            boolean result = provider.saveChunks(true, progress);
            if (SaveThread.queued() > 0 && isLeaving(world)) {
                Session session = IN_BACKGROUND ? new Session(world) : null;
                QUEUED.set(session);
                expect(world, SaveThread.queued(), session);
            }
            return result;
        } finally {
            SaveThread.unlock();
        }
    }

    /** Instead of BTA asking whether it has to wait before it unloads the world. */
    public static boolean isSaving(World world, ChunkLoader loader) {
        if (!isLeaving(world) || !SaveThread.isKnown() || loader.getClass() != ChunkLoaderRegionAsync.class)
            return loader.isSaving();
        if (isDetached(world)) return false;
        Session session = QUEUED.get();
        if (session != null && session.world == world) {
            // Our workers can wait for the save thread, and from here on that waits for us.
            world.close();
            detached = session;
        } else SaveThread.awaitAllCaptured();
        return false;
    }

    /** Whether {@code changeWorld} has to leave this world loaded, because it is still being saved. */
    public static boolean isDetached(World world) {
        Session session = detached;
        return session != null && session.world == world && isLeaving(world);
    }

    /** Unloads the world that was left, if that is possible by now. In every tick. */
    public static void unloadWhenCaptured() {
        Session session = detached;
        if (session == null
                || session.captured.getCount() != 0
                || session.gameThread != TickSlicer.logicalThread()
                || isLeaving(session.world)) return;
        detached = null;
        try {
            session.world.getChunkProvider().unloadAllChunks();
            session.world.onUnload();
        } catch (Throwable failure) {
            WRITES.fail(failure);
            throw failure;
        }
    }

    // ---- Waiting, on any thread.

    /** Returns once everything is written. Throws if that went wrong. */
    public static void await() {
        SaveThread.checkFailure();
        Session session = detached;
        if (session != null && SAVING.get() == session) return;
        if (session != null && ChunkSnapshot.filling() == null) {
            boolean interrupted = false;
            try {
                while (session.captured.getCount() != 0) {
                    SaveThread.checkFailure();
                    try {
                        session.captured.await(100, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                SaveThread.checkFailure();
                unloadWhenCaptured();
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        WRITES.await();
    }

    public static boolean isBusy() {
        SaveThread.checkFailure();
        Session session = detached;
        return session != null && session.captured.getCount() != 0 || WRITES.isBusy();
    }

    // ---- Making snapshots, on BTA's save thread while it holds its lock.

    private static void expect(World world, int chunks, Session session) {
        capturedSession = session;
        chunksLeft = chunks;
        if (chunks == 0) allCaptured();
        else capturedWorld = world;
    }

    /** Instead of BTA writing a chunk from its queue. */
    public static void writeChunk(ChunkLoaderRegion loader, World world, Chunk chunk) throws IOException {
        if (capturedWorld != null) {
            if (world == capturedWorld && loader.getClass() == ChunkLoaderRegion.class) {
                capture(loader, chunk);
                return;
            }
            capturedWorld = null;
            WRITES.fail(new IOException("A chunk of another world is in the queue"));
            allCaptured();
            await();
        }
        loader.saveChunk(world, chunk);
    }

    private static void capture(ChunkLoaderRegion loader, Chunk chunk) {
        World world = capturedWorld;
        boolean last = --chunksLeft == 0;
        if (last) capturedWorld = null;
        var snapshot = new ChunkSnapshot(world.getLevelStorage(), chunk.pos.x, chunk.pos.z);
        snapshot.beginFilling();
        try {
            loader.saveChunk(world, chunk);
            if (!snapshot.isComplete())
                WRITES.fail(new IOException("Could not save the chunk at " + snapshot.x + ", " + snapshot.z));
        } catch (Exception failure) {
            WRITES.fail(failure);
        } finally {
            snapshot.endFilling();
            if (last) allCaptured();
        }
    }

    private static void allCaptured() {
        if (capturedSession != null) {
            // Before anybody can open the world again.
            try {
                if (capturedSession.files != null) WRITES.submit(capturedSession.files);
            } catch (Throwable failure) {
                WRITES.fail(failure);
            } finally {
                capturedSession.captured.countDown();
                capturedSession = null;
            }
        }
        SaveThread.signalAllCaptured();
    }

    /** Whether this thread is making a snapshot, and not writing to a file. */
    public static boolean isCapturing() {
        return ChunkSnapshot.filling() != null;
    }

    /** Instead of BTA opening a region file to write a chunk. */
    public static DataOutputStream openChunk(File directory, int x, int z) {
        var snapshot = ChunkSnapshot.filling();
        if (snapshot == null) return RegionFileCache.getChunkOutputStream(directory, x, z);
        snapshot.open(directory, x, z);
        if (capturedSession != null && capturedSession.files != null) capturedSession.files.addRegion(directory, x, z);
        return new DataOutputStream(snapshot);
    }

    /** Instead of BTA setting the size of the world after it has written a chunk. */
    public static void setSizeOnDisk(LevelData level, long size) {
        var snapshot = ChunkSnapshot.filling();
        if (snapshot == null) level.setSizeOnDisk(size);
        else snapshot.finish(level);
    }

    // ---- The other files.

    /** Instead of BTA giving a file that it has just written its final name. */
    public static boolean rename(File from, File to) {
        boolean renamed = from.renameTo(to);
        var files = FILES.get();
        if (files != null) files.addRenamed(to, renamed);
        return renamed;
    }
}
