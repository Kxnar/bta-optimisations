package dev.kxnar.bta.threads;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Makes threads that do one kind of work in order, and end with the game. */
public final class HelperThread {
    private HelperThread() {}

    /** The thread starts with the first job. */
    public static ExecutorService create(String name) {
        return Executors.newSingleThreadExecutor(job -> {
            var thread = new Thread(null, job, name, 0, false);
            thread.setDaemon(true);
            return thread;
        });
    }
}
