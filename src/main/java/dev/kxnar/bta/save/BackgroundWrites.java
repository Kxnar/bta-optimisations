package dev.kxnar.bta.save;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Writes files on a thread of its own, strictly one after the other. Whoever needs these files calls
 * {@link #await}. The first failure is final: every later {@code await} throws, so that nothing builds upon
 * a save that is incomplete.
 */
public final class BackgroundWrites {
    public interface Write {
        void run() throws Exception;
    }

    private static final int CAPACITY = 64;
    /** A write has one of these from when it is submitted until it is done. */
    private final Semaphore slots = new Semaphore(CAPACITY, true);

    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final ThreadPoolExecutor worker =
            new ThreadPoolExecutor(0, 1, 3, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                var t = new Thread(null, task, "BTA region close", 0L, false);
                t.setDaemon(true);
                return t;
            });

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
