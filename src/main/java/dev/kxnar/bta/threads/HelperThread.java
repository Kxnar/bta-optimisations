package dev.kxnar.bta.threads;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Makes threads for a single kind of work, for what does not fit the {@link WorkerPool}. They end with the game. Their
 * names begin with BTA, so that they are easy to find in a debugger or profiler.
 */
public final class HelperThread {
    private HelperThread() {}

    /** One thread that does its jobs in order. It starts with the first one. */
    public static ExecutorService create(String name) {
        return Executors.newSingleThreadExecutor(factory(name));
    }

    /** The same with several threads, which end when they have not had any work for three seconds. */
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
