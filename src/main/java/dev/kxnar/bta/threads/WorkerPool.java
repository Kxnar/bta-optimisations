package dev.kxnar.bta.threads;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The background threads that all of the mod's parallel work runs on. All methods may be called from any thread.
 *
 * <p>The pool has no queue. Each {@link Source} keeps its own jobs, and whenever a worker is free it asks the sources for
 * their best one. So the chunk nearest to the player is always next, even if the player has moved since it was asked for.
 *
 * <p>{@link WorkerLimit} decides how many workers may run. Those above the limit are the reserve, which only wakes up for
 * urgent jobs.
 */
public final class WorkerPool {
    public interface Source {
        /** Runs at most one job of this kind on this thread. Returns false if none is ready. */
        boolean work(Worker worker, int kind);
    }

    /** Something on the game thread is waiting for the result. */
    public static final int URGENT = 0;

    public static final int NORMAL = 1;
    /** Saves and other work that nobody is waiting for. */
    public static final int IDLE = 2;

    public static final int SIZE = size();

    private static final int MAX_SIZE = 64;
    private static final long LONGEST_SLEEP_MILLIS = 250;

    private static final CopyOnWriteArrayList<Source> SOURCES = new CopyOnWriteArrayList<>();
    /** A copy of {@link #SOURCES}, because going through an array does not allocate an iterator. */
    private static volatile Source[] sources = new Source[0];

    private static final Worker[] WORKERS = new Worker[SIZE];
    private static boolean started;

    /**
     * These only count up. A worker reads them, looks for a job, and only goes to sleep if they still have the same
     * value. Otherwise a job added in between would lie there with everybody asleep.
     */
    private static final AtomicInteger JOBS_ADDED = new AtomicInteger(), URGENT_JOBS_ADDED = new AtomicInteger();

    private static final Object IDLE_LOCK = new Object(), RESERVE_LOCK = new Object();
    private static volatile int idleWorkers;

    private WorkerPool() {}

    private static int size() {
        int processors = Runtime.getRuntime().availableProcessors();
        int leftForTheGame = Math.max(1, processors / 4);
        int size = Integer.getInteger("btaopt.workers", processors - leftForTheGame);
        return Math.max(1, Math.min(MAX_SIZE, size));
    }

    /** Adds a source that workers ask after all others. The first source starts the threads. */
    public static void join(Source source) {
        join(source, SOURCES.size());
    }

    /** Adds a source that workers ask before all others. */
    public static void joinFirst(Source source) {
        join(source, 0);
    }

    private static synchronized void join(Source source, int index) {
        if (!SOURCES.contains(source)) {
            SOURCES.add(index, source);
            sources = SOURCES.toArray(new Source[0]);
        }
        if (!started) {
            started = true;
            for (int i = 0; i < SIZE; i++) {
                WORKERS[i] = new Worker(i);
                WORKERS[i].start();
            }
        }
        wake();
    }

    public static synchronized void leave(Source source) {
        if (SOURCES.remove(source)) sources = SOURCES.toArray(new Source[0]);
    }

    /** Call after making jobs available. Cheap when every worker is busy. */
    public static void wake() {
        JOBS_ADDED.incrementAndGet();
        if (idleWorkers != 0)
            synchronized (IDLE_LOCK) {
                IDLE_LOCK.notifyAll();
            }
    }

    /** For one more job, such as the next save. */
    public static void wakeOne() {
        JOBS_ADDED.incrementAndGet();
        if (idleWorkers != 0)
            synchronized (IDLE_LOCK) {
                IDLE_LOCK.notify();
            }
    }

    /** A sample for the frame budget. Workers may finish or start a job during the count. */
    static boolean allBusy(int limit) {
        for (int i = 0; i < limit; i++) {
            Worker worker = WORKERS[i];
            if (worker == null || worker.jobStart == 0) return false;
        }
        return true;
    }

    /** Call after making {@link #URGENT} jobs available. Also wakes the reserve. */
    public static void wakeForUrgentJob() {
        URGENT_JOBS_ADDED.incrementAndGet();
        wake();
        if (WorkerLimit.current() < SIZE) wakeReserve();
    }

    static void wakeReserve() {
        synchronized (RESERVE_LOCK) {
            RESERVE_LOCK.notifyAll();
        }
    }

    /** The {@link System#nanoTime} at which the longest running job began, or now if there is none. */
    public static long oldestJobStart() {
        long now = System.nanoTime(), oldest = now;
        for (Worker worker : WORKERS) {
            long start = worker == null ? 0 : worker.jobStart;
            // Not start < oldest: nanoTime may overflow, and then only the difference is right.
            if (start != 0 && start - oldest < 0) oldest = start;
        }
        return oldest;
    }

    static void run(Worker worker) {
        while (true) {
            int jobsSeen = JOBS_ADDED.get(), urgentJobsSeen = URGENT_JOBS_ADDED.get();
            boolean inReserve = worker.index >= WorkerLimit.current();
            if (runOneJob(worker, inReserve ? URGENT : IDLE)) continue;
            if (inReserve) sleepInReserve(worker, urgentJobsSeen);
            else sleep(worker, jobsSeen);
        }
    }

    /** Runs the most important job there is. Returns false if there is none up to this kind. */
    private static boolean runOneJob(Worker worker, int lastKind) {
        Source[] current = sources;
        for (int kind = URGENT; kind <= lastKind; kind++)
            for (Source source : current) {
                worker.jobStart = System.nanoTime();
                try {
                    if (source.work(worker, kind)) return true;
                } catch (Throwable failure) {
                    // Sources handle their own failures. This one slipped through, but it must not end the worker.
                    System.getLogger("BTA Optimisations")
                            .log(System.Logger.Level.ERROR, "Background job failed", failure);
                    return true;
                } finally {
                    worker.jobStart = 0;
                }
            }
        return false;
    }

    private static void sleep(Worker worker, int jobsSeen) {
        synchronized (IDLE_LOCK) {
            idleWorkers++;
            try {
                if (JOBS_ADDED.get() == jobsSeen) IDLE_LOCK.wait(LONGEST_SLEEP_MILLIS);
            } catch (InterruptedException ignored) {
                // Nothing interrupts a worker, and looking for a job again does no harm.
            } finally {
                idleWorkers--;
                // The limit may have fallen while we slept. Pass a single wake on to a worker that can take it.
                if (worker.index >= WorkerLimit.current() && JOBS_ADDED.get() != jobsSeen) IDLE_LOCK.notify();
            }
        }
    }

    private static void sleepInReserve(Worker worker, int urgentJobsSeen) {
        synchronized (RESERVE_LOCK) {
            try {
                if (worker.index >= WorkerLimit.current() && URGENT_JOBS_ADDED.get() == urgentJobsSeen)
                    RESERVE_LOCK.wait(LONGEST_SLEEP_MILLIS);
            } catch (InterruptedException ignored) {
                // Nothing interrupts a worker, and looking for a job again does no harm.
            }
        }
    }
}
