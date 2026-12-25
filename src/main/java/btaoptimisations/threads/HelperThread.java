package btaoptimisations.threads;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Makes threads for a single kind of work that does not fit the {@link WorkerPool}. They do not keep the game from ending.
 * Begin their names with "BTA", so that they are easy to find in a profiler.
 */
public final class HelperThread {
    private HelperThread() {}

    /** One thread that does its jobs in order. It starts with the first job. */
    public static ExecutorService create(String name) {
        return Executors.newSingleThreadExecutor(factory(name));
    }

    /** Several threads, which end after three seconds without work. */
    public static ThreadPoolExecutor createPool(String name, int threads) {
        var pool = new ThreadPoolExecutor(
                threads, threads, 3, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory(name));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    public static ThreadFactory factory(String name) {
        return job -> {
            var thread = new Thread(null, job, name, 0, false);
            thread.setDaemon(true);
            return thread;
        };
    }
}
