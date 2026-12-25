package btaoptimisations.save;

import btaoptimisations.threads.HelperThread;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Writes files on its own thread, strictly one after the other. Call {@link #await} before using any of these files. All
 * methods may be called from any thread.
 *
 * <p>After the first failure, every {@code await} throws, so that nobody overwrites a save that is incomplete.
 */
public final class BackgroundWrites {
    public interface Write {
        void run() throws Exception;
    }

    private static final int CAPACITY = 64;
    /** Each write takes one when it is submitted and gives it back when it is done. */
    private final Semaphore slots = new Semaphore(CAPACITY, true);

    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final ThreadPoolExecutor worker = HelperThread.createPool("BTA background writes", 1);

    /** Waits if there are too many already. */
    public void submit(Write write) {
        slots.acquireUninterruptibly();
        Runnable task = () -> {
            try {
                write.run();
            } catch (Throwable error) {
                fail(error);
            } finally {
                slots.release();
            }
        };
        try {
            worker.execute(task);
        } catch (RejectedExecutionException shuttingDown) {
            slots.release();
            await();
            slots.acquireUninterruptibly();
            task.run();
        }
    }

    void fail(Throwable error) {
        if (failure.compareAndSet(null, error))
            System.getLogger("BTA Optimisations")
                    .log(
                            System.Logger.Level.ERROR,
                            "Final save failed. Refusing to reopen or delete saves in this process.",
                            error);
    }

    public boolean isBusy() {
        return slots.availablePermits() != CAPACITY;
    }

    /** Returns once everything submitted so far is written. Throws if any write has ever failed. */
    public void await() {
        if (isBusy()) {
            slots.acquireUninterruptibly(CAPACITY);
            slots.release(CAPACITY);
        }
        Throwable error = failure.get();
        if (error != null) throw new IllegalStateException("Final region write failed", error);
    }
}
