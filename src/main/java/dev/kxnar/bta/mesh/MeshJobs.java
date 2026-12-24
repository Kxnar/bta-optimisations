package dev.kxnar.bta.mesh;

import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.threads.Worker;
import dev.kxnar.bta.threads.WorkerPool;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.world.World;

/**
 * Jobs from when {@link MeshScheduler} makes them until they are done. Workers take the nearest one. The game thread may
 * also take jobs, while it waits for something that the player has just done.
 */
final class MeshJobs implements WorkerPool.Source {
    /** Guards the two queues, {@link #running}, and what {@link MeshJob} says. */
    private final Object lock = new Object();

    private final MeshJobQueue waiting = new MeshJobQueue();
    /** Those that the current frame waits for. */
    private final ArrayDeque<MeshJob> urgent = new ArrayDeque<>();
    /** How many jobs threads are busy with. */
    private int running;

    private final ConcurrentLinkedQueue<MeshJob> finished = new ConcurrentLinkedQueue<>();
    /** The game thread while it waits for {@link #finished}, or null. */
    private volatile Thread waiter;

    private volatile World world;
    private boolean hasJoined, hasReported;

    // For the option trace.
    private long sectionsBuilt, nanosSpent;

    /** There must not be any jobs. */
    void setWorld(World world) {
        this.world = world;
        if (!hasJoined) WorkerPool.joinFirst(this);
        hasJoined = true;
    }

    // ---- For the scheduler.

    void add(List<MeshJob> jobs) {
        synchronized (lock) {
            for (var job : jobs) waiting.add(job);
        }
        WorkerPool.wake();
    }

    void addUrgent(MeshJob job) {
        synchronized (lock) {
            urgent.add(job);
        }
        WorkerPool.wakeForUrgentJob();
    }

    /** Puts a job in front of all others if no thread has begun with it. */
    void makeUrgent(MeshJob job) {
        boolean wasWaiting;
        synchronized (lock) {
            wasWaiting = waiting.remove(job);
        }
        if (wasWaiting) addUrgent(job);
    }

    /**
     * Has a job build more sections.
     *
     * @return false if a thread has begun with it, so that it is too late for that
     */
    boolean extend(MeshJob job, int sections) {
        synchronized (lock) {
            if (job.isTaken) return false;
            job.sections |= sections;
            return true;
        }
    }

    /** Sorts them again after the player has moved. */
    void updateDistances(ToDoubleFunction<MeshJob> distance) {
        synchronized (lock) {
            waiting.updateDistances(distance);
        }
    }

    void cancel(MeshJob job) {
        job.isCancelled = true;
        synchronized (lock) {
            if (!job.isTaken && !waiting.remove(job)) urgent.remove(job);
        }
    }

    /** Forgets all jobs, and waits for those that a thread has begun with. */
    void cancelAll() {
        boolean isInterrupted = false;
        synchronized (lock) {
            waiting.cancelAll();
            for (var job : urgent) job.isCancelled = true;
            urgent.clear();
            while (running != 0) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    isInterrupted = true;
                }
            }
        }
        for (MeshJob job; (job = finished.poll()) != null; ) job.releaseResults();
        if (isInterrupted) Thread.currentThread().interrupt();
    }

    boolean hasFinished() {
        return !finished.isEmpty();
    }

    /** Returns a job that is done, or null. */
    MeshJob takeFinished() {
        return finished.poll();
    }

    /** Works on an urgent job, or waits for one that another thread works on. Returns after a short time in any case. */
    void helpWithUrgentJobs() {
        var job = take(WorkerPool.URGENT);
        if (job != null) {
            run(MeshScratch.ofGameThread(), job, false);
            return;
        }
        waiter = Thread.currentThread();
        if (finished.isEmpty()) LockSupport.parkNanos(100_000);
        waiter = null;
    }

    // ---- Any thread.

    @Override
    public boolean work(Worker worker, int kind) {
        if (kind == WorkerPool.IDLE) return false;
        var job = take(kind);
        if (job == null) return false;
        run(MeshScratch.of(worker), job, true);
        return true;
    }

    private MeshJob take(int kind) {
        synchronized (lock) {
            MeshJob job;
            if (kind == WorkerPool.URGENT) job = urgent.poll();
            else job = waiting.isEmpty() ? null : waiting.takeNearest();
            if (job == null) return null;
            job.isTaken = true;
            running++;
            return job;
        }
    }

    private void run(MeshScratch scratch, MeshJob job, boolean onWorker) {
        long start = System.nanoTime();
        int sections = 0;
        try {
            for (int rest = job.sections; rest != 0 && !job.isCancelled; rest &= rest - 1) {
                int y = Integer.numberOfTrailingZeros(rest);
                job.built[y] = build(scratch, job, y, onWorker);
                sections++;
            }
        } finally {
            if (job.isCancelled) job.releaseResults();
            else finished.add(job);
            synchronized (lock) {
                sectionsBuilt += sections;
                nanosSpent += System.nanoTime() - start;
                if (--running == 0) lock.notifyAll();
            }
            var thread = waiter;
            if (thread != null) LockSupport.unpark(thread);
        }
    }

    /** Builds a section on this thread. On a worker the result can be {@link SectionMesh#RETRY}. */
    SectionMesh build(MeshScratch scratch, MeshJob job, int y, boolean onWorker) {
        try {
            return scratch.mesher.build(scratch, world, job.neighbours, job.x << 4, y << 4, job.z << 4, onWorker);
        } catch (MeshScratch.NeedsGameThread expected) {
            return SectionMesh.RETRY;
        } catch (RuntimeException | AssertionError failure) {
            // On a worker the world can change in the middle of a build. On the game thread the failure is real.
            if (!onWorker) throw failure;
            if (!hasReported || Audit.ON) {
                hasReported = true;
                System.getLogger("BTA Optimisations")
                        .log(System.Logger.Level.WARNING, "Section will be built again", failure);
            }
            return SectionMesh.RETRY;
        }
    }

    String describe() {
        synchronized (lock) {
            return "waiting=" + waiting.size() + " urgent=" + urgent.size() + " running=" + running + " finished="
                    + finished.size() + " built=" + sectionsBuilt + " us-per-section="
                    + nanosSpent / 100 / Math.max(1, sectionsBuilt) / 10.0;
        }
    }
}
