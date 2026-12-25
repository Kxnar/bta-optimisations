package dev.kxnar.bta.save;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** One FIFO for the client's shared region cache. Admission includes the running job. */
public final class WriteFence {
    public interface Write {
        void publish() throws Exception;
    }

    private static final int CAPACITY = 64;
    private final Semaphore slots = new Semaphore(CAPACITY, true);
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final ThreadPoolExecutor worker =
            new ThreadPoolExecutor(0, 1, 3, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                var t = new Thread(null, task, "BTA region close", 0L, false);
                t.setDaemon(true);
                return t;
            });

    public void submit(Write write) {
        slots.acquireUninterruptibly();
        Runnable task = () -> {
            try {
                write.publish();
            } catch (Throwable error) {
                fail(error);
            } finally {
                slots.release();
            }
        };
        try {
            worker.execute(task);
        } catch (RejectedExecutionException rejected) {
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

    public boolean busy() {
        return slots.availablePermits() != CAPACITY;
    }

    public void await() {
        if (busy()) {
            slots.acquireUninterruptibly(CAPACITY);
            slots.release(CAPACITY);
        }
        Throwable error = failure.get();
        if (error != null) throw new IllegalStateException("Final region write failed", error);
    }
}
