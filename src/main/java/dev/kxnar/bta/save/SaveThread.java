package dev.kxnar.bta.save;

import java.util.Queue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Access to BTA's save thread, for any thread.
 *
 * <p>That thread ({@code ChunkLoaderRegionAsync$ChunkSaveThread}) takes a chunk and its world from two queues and writes the
 * chunk to a region file. It holds a lock from taking the chunk until the file is written, and everybody who adds a chunk
 * needs the same lock. {@code SaveQueueMixin} replaces its queue of chunks with a {@link SaveQueue} and calls
 * {@link #register} before the thread starts.
 */
public final class SaveThread {
    private static Lock lock;
    private static Condition allCaptured;
    private static SaveQueue<Chunk> chunks;
    private static Queue<World> worlds;
    private static volatile Throwable failure;

    private SaveThread() {}

    /** BTA has one writer for the whole process. No later save can drain its queue if it dies. */
    public static void failed(Throwable cause) {
        failure = cause;
    }

    public static void checkFailure() {
        Throwable cause = failure;
        if (cause != null) throw new IllegalStateException("Chunk save thread failed", cause);
    }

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
     * Whether this column of this world still has to be written. If not, the region file is up to date. May have to wait
     * until a chunk is written.
     */
    public static boolean hasToWrite(World world, int x, int z) {
        checkFailure();
        if (lock == null || !chunks.mentions(x, z)) return false;
        lock.lock();
        try {
            checkFailure();
            return chunks.pending(worlds, world, x, z);
        } finally {
            lock.unlock();
        }
    }

    /** Whether any column in any world may still have to be written. Never waits. */
    public static boolean mayHaveAnyToWrite() {
        return chunks != null && chunks.hasAny();
    }

    /** Whether a column at this place in any world may still have to be written. Never waits. */
    public static boolean mayHaveToWrite(int x, int z) {
        return chunks != null && chunks.mentions(x, z);
    }

    /** Takes the lock if there is nothing to write and nobody else has it. */
    static boolean lockIfIdle() {
        checkFailure();
        if (lock == null || !lock.tryLock()) return false;
        if (failure == null && chunks.isEmpty()) return true;
        lock.unlock();
        checkFailure();
        return false;
    }

    static void lock() {
        lock.lock();
    }

    static void unlock() {
        lock.unlock();
    }

    /** How many chunks are waiting. Lock held. */
    static int queued() {
        return chunks.size();
    }

    /** Waits until {@link #signalAllCaptured}, or until the queue is empty in some other way. */
    static void awaitAllCaptured() {
        boolean interrupted = false;
        lock.lock();
        try {
            while (!chunks.isEmpty()) {
                checkFailure();
                try {
                    allCaptured.await(1, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            checkFailure();
        } finally {
            lock.unlock();
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    /** Lock held. */
    static void signalAllCaptured() {
        if (allCaptured != null) allCaptured.signalAll();
    }
}
