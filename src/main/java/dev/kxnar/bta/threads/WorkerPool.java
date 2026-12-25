package dev.kxnar.bta.threads;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The background threads for everything that can leave the game thread.
 *
 * The pool has no queue. Whoever has work is a {@link Source}, keeps its own jobs, and is asked for
 * the best one whenever a worker is free. So a job that is no longer needed never has to be taken out
 * of a queue, and the nearest chunk is always next even if the player has moved.
 *
 * {@link WorkerLimit} decides how many of the workers may run at the moment. Those above the limit are
 * the reserve and only wake up for urgent jobs.
 */
public final class WorkerPool {
    public interface Source {
        /** Runs at most one job of this kind on this thread. Returns false if none is ready. */
        boolean work(Worker worker, int kind);
    }

    /** Something on the game thread is waiting for the result. */
    public static final int URGENT = 0;

    public static final int NORMAL = 1;
    /** Saves and other work that nobody looks at. */
    public static final int IDLE = 2;

    /** How many threads there are. A quarter of the processors is left to the game. */
    public static final int SIZE = size();

    /** A worker that has nothing to do looks again after this time even if nobody woke it. */
    private static final long LONGEST_SLEEP_MILLIS = 250;

    private static final CopyOnWriteArrayList<Source> SOURCES = new CopyOnWriteArrayList<>();
    /** The same as an array, for the workers. */
    private static volatile Source[] sources = new Source[0];

    private static final Worker[] WORKERS = new Worker[SIZE];
    private static boolean started;

    /** These only count up. A worker that finds one unchanged knows that it has not missed a call to wake up. */
    private static final AtomicInteger JOBS_ADDED = new AtomicInteger(), URGENT_JOBS_ADDED = new AtomicInteger();

    private static final Object IDLE_LOCK = new Object(), RESERVE_LOCK = new Object();
    private static volatile int idleWorkers;

    private WorkerPool() {}

    private static int size() {
        int cpus = Runtime.getRuntime().availableProcessors();
        int fallback = Math.max(1, cpus - Math.max(1, cpus / 4));
        return Math.max(1, Math.min(64, Integer.getInteger("btaopt.workers", fallback)));
    }

    // ---- For those who have work.

    /** From now on, ask this source for jobs after all others. */
    public static void join(Source source) {
        join(source, SOURCES.size());
    }

    /** From now on, ask this source for jobs before all others. */
    public static void joinFirst(Source source) {
        join(source, 0);
    }

    private static synchronized void join(Source source, int at) {
        if (!SOURCES.contains(source)) {
            SOURCES.add(at, source);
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

    /** The same for {@link #URGENT} jobs, which the reserve helps with. */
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

    /** When the job that has been running for the longest began, or now. */
    public static long oldestJobStart() {
        long now = System.nanoTime(), oldest = now;
        for (Worker worker : WORKERS) {
            long start = worker == null ? 0 : worker.jobStart;
            if (start != 0 && start - oldest < 0) oldest = start;
        }
        return oldest;
    }

    // ---- What a worker does.

    static void run(Worker worker) {
        for (; ; ) {
            // Read before looking for work, so that a job added after that is noticed before going to sleep.
            int jobsSeen = JOBS_ADDED.get(), urgentJobsSeen = URGENT_JOBS_ADDED.get();
            boolean inReserve = worker.index >= WorkerLimit.current();
            if (runOneJob(worker, inReserve ? URGENT : IDLE)) continue;
            if (inReserve) sleepInReserve(worker, urgentJobsSeen);
            else sleep(jobsSeen);
        }
    }

    /** Runs the most important job there is, up to this kind. */
    private static boolean runOneJob(Worker worker, int lastKind) {
        Source[] current = sources;
        for (int kind = URGENT; kind <= lastKind; kind++)
            for (Source source : current) {
                worker.jobStart = System.nanoTime();
                try {
                    if (source.work(worker, kind)) return true;
                } catch (Throwable failure) {
                    // Sources report their own failures. Nothing may end a worker.
                    System.getLogger("BTA Optimisations")
                            .log(System.Logger.Level.ERROR, "Background job failed", failure);
                    return true;
                } finally {
                    worker.jobStart = 0;
                }
            }
        return false;
    }

    private static void sleep(int jobsSeen) {
        synchronized (IDLE_LOCK) {
            idleWorkers++;
            try {
                if (JOBS_ADDED.get() == jobsSeen) IDLE_LOCK.wait(LONGEST_SLEEP_MILLIS);
            } catch (InterruptedException ignored) {
                // Look for work again.
            } finally {
                idleWorkers--;
            }
        }
    }

    private static void sleepInReserve(Worker worker, int urgentJobsSeen) {
        synchronized (RESERVE_LOCK) {
            try {
                if (worker.index >= WorkerLimit.current() && URGENT_JOBS_ADDED.get() == urgentJobsSeen)
                    RESERVE_LOCK.wait(LONGEST_SLEEP_MILLIS);
            } catch (InterruptedException ignored) {
                // Look for work again.
            }
        }
    }
}
