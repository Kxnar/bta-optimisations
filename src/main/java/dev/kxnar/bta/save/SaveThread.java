package dev.kxnar.bta.save;

import java.util.Queue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;

/**
 * What the rest of the mod may know and do about BTA's save thread.
 *
 * <p>That thread ({@code ChunkLoaderRegionAsync$ChunkSaveThread}) takes a chunk and its world from two queues
 * and writes it to a region file. It holds a lock from taking the chunk until the file is written, and
 * everybody who adds a chunk needs the same lock. The queues are {@link SaveQueue}s, see
 * {@code SaveQueueMixin}. All fields are set before that thread starts.
 */
public final class SaveThread {
    private static Lock lock;
    private static Condition allCaptured;
    private static SaveQueue<Chunk> chunks;
    private static Queue<World> worlds;

    private SaveThread() {}

    public static void register(SaveQueue<Chunk> chunkQueue, Queue<World> worldQueue, Lock queueLock) {
        allCaptured = queueLock.newCondition();
        chunks = chunkQueue;
        worlds = worldQueue;
        lock = queueLock;
    }

    static boolean isKnown() {
        return lock != null;
    }

    /**
     * Whether this column of this world still has to be written. If not, the region file is current. Waits
     * for the chunk that is being written, unless no chunk at that place is waiting.
     */
    public static boolean hasToWrite(World world, int x, int z) {
        if (lock == null || !chunks.mentions(x, z)) return false;
        lock.lock();
        try {
            return chunks.pending(worlds, world, x, z);
        } finally {
            lock.unlock();
        }
    }

    /** Whether a column at this place in any world may still have to be written. Never waits. */
    public static boolean mayHaveToWrite(int x, int z) {
        return chunks != null && chunks.mentions(x, z);
    }

    /** Takes the lock if there is nothing to write and nobody else has it. */
    static boolean lockIfIdle() {
        if (lock == null || !lock.tryLock()) return false;
        if (chunks.isEmpty()) return true;
        lock.unlock();
        return false;
    }

    static void lock() {
        lock.lock();
    }

    static void unlock() {
        lock.unlock();
    }

    /** How many chunks wait. With the lock held. */
    static int queued() {
        return chunks.size();
    }

    /** Waits until {@link #signalAllCaptured}, or until the queue is empty in some other way. */
    static void awaitAllCaptured() {
        boolean interrupted = false;
        lock.lock();
        try {
            while (!chunks.isEmpty()) {
                try {
                    allCaptured.await(1, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            lock.unlock();
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    /** With the lock held. */
    static void signalAllCaptured() {
        if (allCaptured != null) allCaptured.signalAll();
    }
}
