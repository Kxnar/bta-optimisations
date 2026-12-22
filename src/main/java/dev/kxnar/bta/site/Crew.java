package dev.kxnar.bta.site;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** One pool for everything that can leave the game thread. */
public final class Crew {
    public interface Source {
        /** Run at most one job on this thread. Return false if nothing is ready. */
        boolean work(Worker worker,int band);
    }
    /** Something on the game thread is waiting for the result. */
    public static final int URGENT=0;
    public static final int NORMAL=1;
    /** Saves and other work that nobody looks at. */
    public static final int IDLE=2;

    public static final int SIZE=size();
    private static final CopyOnWriteArrayList<Source> SOURCES=new CopyOnWriteArrayList<>();
    private static final AtomicInteger EPOCH=new AtomicInteger();
    private static final Object REST=new Object();
    private static volatile int resting;
    private static boolean started;

    private Crew() {}

    private static int size() {
        int cpus=Runtime.getRuntime().availableProcessors();
        int fallback=Math.max(1,cpus-Math.max(1,cpus/4));
        return Math.max(1,Math.min(64,Integer.getInteger("btaopt.workers",fallback)));
    }

    public static void join(Source source) { join(source,SOURCES.size()); }

    /** Like join, but asked for work before every other source. */
    public static void lead(Source source) { join(source,0); }

    private static synchronized void join(Source source,int at) {
        if (!SOURCES.contains(source)) SOURCES.add(at,source);
        if (!started) {
            started=true;
            for (int i=0;i<SIZE;i++) new Worker(i).start();
        }
        wake();
    }

    public static void leave(Source source) { SOURCES.remove(source); }

    /** Call after making jobs available. Cheap when every worker is busy. */
    public static void wake() {
        EPOCH.incrementAndGet();
        if (resting!=0) synchronized (REST) { REST.notifyAll(); }
    }

    static void work(Worker worker) {
        for (;;) {
            int seen=EPOCH.get();
            boolean busy=false;
            search:
            for (int band=URGENT;band<=IDLE;band++) for (Source source:SOURCES) {
                try { busy=source.work(worker,band); }
                catch (Throwable failure) {
                    // Sources report their own failures. Nothing may end a worker.
                    System.getLogger("BTA Optimisations").log(System.Logger.Level.ERROR,"Background job failed",failure);
                    busy=true;
                }
                if (busy) break search;
            }
            if (busy) continue;
            synchronized (REST) {
                resting++;
                try { if (EPOCH.get()==seen) REST.wait(250); }
                catch (InterruptedException ignored) { /* recheck */ }
                finally { resting--; }
            }
        }
    }
}
