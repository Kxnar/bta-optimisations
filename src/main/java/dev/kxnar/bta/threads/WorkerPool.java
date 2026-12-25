package dev.kxnar.bta.threads;

import dev.kxnar.bta.pacing.TickSlicer;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** One pool for everything that can leave the game thread. */
public final class WorkerPool {
    public interface Source {
        /** Run at most one job on this thread. Return false if nothing is ready. */
        boolean work(Worker worker, int band);
    }
    /** Something on the game thread is waiting for the result. */
    public static final int URGENT = 0;

    public static final int NORMAL = 1;
    /** Saves and other work that nobody looks at. */
    public static final int IDLE = 2;

    public static final int SIZE = size();
    private static final CopyOnWriteArrayList<Source> SOURCES = new CopyOnWriteArrayList<>();
    private static volatile Source[] sources = new Source[0];
    private static final AtomicInteger EPOCH = new AtomicInteger(), ALARMS = new AtomicInteger();
    private static final Object REST = new Object(), RESERVE = new Object();
    private static volatile int resting;
    private static boolean started;

    private WorkerPool() {}

    private static int size() {
        int cpus = Runtime.getRuntime().availableProcessors();
        int fallback = Math.max(1, cpus - Math.max(1, cpus / 4));
        return Math.max(1, Math.min(64, Integer.getInteger("btaopt.workers", fallback)));
    }

    public static void join(Source source) {
        join(source, SOURCES.size());
    }

    /** Like join, but asked for work before every other source. */
    public static void lead(Source source) {
        join(source, 0);
    }

    private static synchronized void join(Source source, int at) {
        if (!SOURCES.contains(source)) {
            SOURCES.add(at, source);
            sources = SOURCES.toArray(new Source[0]);
        }
        if (!started) {
            started = true;
            for (int i = 0; i < SIZE; i++) (crew[i] = new Worker(i)).start();
        }
        wake();
    }

    public static synchronized void leave(Source source) {
        if (SOURCES.remove(source)) sources = SOURCES.toArray(new Source[0]);
    }

    /** Call after making jobs available. Cheap when every worker is busy. */
    public static void wake() {
        EPOCH.incrementAndGet();
        if (resting != 0)
            synchronized (REST) {
                REST.notifyAll();
            }
    }

    /** The same for jobs in the band {@link #URGENT}, which every worker helps with. */
    public static void alarm() {
        ALARMS.incrementAndGet();
        wake();
        if (limit < SIZE)
            synchronized (RESERVE) {
                RESERVE.notifyAll();
            }
    }

    // ---- How many work while somebody is playing. More of them fill the view
    // sooner, but they share their caches, memory and, in a laptop, one power
    // budget with the game thread and the graphics processor. All of these run
    // slower then, and the frames with them. So the crew grows while frames are
    // short and shrinks when they are not.

    private static final int LEAST = Math.min(SIZE, Math.max(1, Integer.getInteger("btaopt.leastWorkers", 1)));
    /**
     * Nanoseconds of work per frame above which the crew shrinks, and below which it may grow. That
     * includes waiting for a processor, and for graphics that share their power and memory with the
     * workers. It leaves out a graphics card, vsync and a frame limit, which fewer workers would not shorten.
     */
    private static final long LONG = Long.getLong("btaopt.frameMicros", 5500) * 1000, SHORT = LONG * 3 / 4;

    private static final boolean TRACE = Boolean.getBoolean("btaopt.trace");
    private static final long WINDOW = 75_000_000;
    private static volatile int limit = SIZE;
    private static long last, began, spent, waited;
    private static int frames;
    private static long sum, windows;

    /** The game thread stands still while a slice of a tick runs on another one. */
    private static long used() {
        return ThreadCpuTime.used() + TickSlicer.total;
    }

    /** The game thread is about to show a frame. */
    public static void frame() {
        long now = System.nanoTime(), gap = now - last;
        last = now;
        frames++;
        // Loading screens and pauses say nothing about frames.
        if (gap > 1_000_000_000L) limit(Math.max(LEAST, SIZE / 2));
        else if (now - began < WINDOW) return;
        else {
            long used = used(), mean = (used - spent + waited) / frames;
            sum += limit;
            windows++;
            if (TRACE)
                System.out.println("STREAM_CREW limit=" + limit + " frames=" + frames + " used="
                        + (used - spent) / frames / 1000 + " waited=" + waited / frames / 1000);
            if (mean > LONG) limit(Math.max(LEAST, mean > 2 * LONG ? limit / 2 : limit - 1));
            else if (mean < SHORT) limit(Math.min(SIZE, limit + 1));
        }
        began = now;
        spent = used();
        waited = 0;
        frames = 0;
    }

    /** The game thread has waited this long for graphics on the same chip. */
    public static void waited(long nanos) {
        waited += nanos;
    }

    /** Nobody sees frames now, so everybody works. */
    public static void rally() {
        limit(SIZE);
    }

    private static void limit(int next) {
        int before = limit;
        limit = next;
        if (next > before)
            synchronized (RESERVE) {
                RESERVE.notifyAll();
            }
    }

    public static String stats() {
        return "CREW size=" + SIZE + " limit=" + limit + " mean=" + (windows == 0 ? SIZE : sum / windows);
    }

    private static final Worker[] crew = new Worker[SIZE];
    /** When the job that has been running for the longest began, or now. */
    public static long oldest() {
        long now = System.nanoTime(), oldest = now;
        for (Worker worker : crew) {
            long since = worker == null ? 0 : worker.since;
            if (since != 0 && since - oldest < 0) oldest = since;
        }
        return oldest;
    }

    static void work(Worker worker) {
        for (; ; ) {
            int seen = EPOCH.get(), heard = ALARMS.get();
            boolean busy = false, reserve = worker.index >= limit;
            Source[] list = sources;
            search:
            for (int band = URGENT; band <= (reserve ? URGENT : IDLE); band++)
                for (int i = 0; i < list.length; i++) {
                    worker.since = System.nanoTime();
                    try {
                        busy = list[i].work(worker, band);
                    } catch (Throwable failure) {
                        // Sources report their own failures. Nothing may end a worker.
                        System.getLogger("BTA Optimisations")
                                .log(System.Logger.Level.ERROR, "Background job failed", failure);
                        busy = true;
                    } finally {
                        worker.since = 0;
                    }
                    if (busy) break search;
                }
            if (busy) continue;
            if (reserve) {
                synchronized (RESERVE) {
                    try {
                        if (worker.index >= limit && ALARMS.get() == heard) RESERVE.wait(250);
                    } catch (InterruptedException ignored) {
                        /* recheck */
                    }
                }
                continue;
            }
            synchronized (REST) {
                resting++;
                try {
                    if (EPOCH.get() == seen) REST.wait(250);
                } catch (InterruptedException ignored) {
                    /* recheck */
                } finally {
                    resting--;
                }
            }
        }
    }
}
