package dev.kxnar.bta.mesh;

import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.threads.Worker;
import dev.kxnar.bta.threads.WorkerPool;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.world.World;

/**
 * The jobs that {@link MeshScheduler} has made and that are not shown yet. Workers take the nearest one. The game thread
 * helps with urgent ones.
 */
final class MeshJobs implements WorkerPool.Source {
    /** Guards all queues, {@link #running}, and what {@link MeshJob} says. */
    private final Object lock = new Object();

    private final MeshJobQueue waiting = new MeshJobQueue();
    /** Jobs that the current frame waits for. */
    private final ArrayDeque<MeshJob> urgent = new ArrayDeque<>();
    /** How many jobs are being worked on. */
    private int running;

    private final Results finished = new Results();

    /** Under the jobs lock. An edit can arrive before, during or after the build of its column. */
    static final class Results {
        private final ArrayDeque<MeshJob> edits = new ArrayDeque<>(), terrain = new ArrayDeque<>();

        void add(MeshJob job) {
            if (job.isUrgent) edits.add(job);
            else terrain.add(job);
        }

        void resumeNext(MeshJob job) {
            (job.isUrgent ? edits : terrain).addFirst(job);
        }

        void promote(MeshJob job) {
            if (job.isUrgent) return;
            job.isUrgent = true;
            if (job.isTaken && terrain.remove(job)) edits.add(job);
        }

        MeshJob poll(boolean editsOnly) {
            var job = edits.poll();
            return job == null && !editsOnly ? terrain.poll() : job;
        }

        int size() {
            return edits.size() + terrain.size();
        }
    }

    /** The game thread while it waits for {@link #finished}, or null. */
    private volatile Thread waiter;

    private volatile World world;
    private boolean hasJoined, hasReported;

    // For the option trace.
    private long sectionsBuilt, nanosSpent;

    /** Only call this while there are no jobs. */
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
            job.isUrgent = true;
            urgent.add(job);
        }
        WorkerPool.wakeForUrgentJob();
    }

    /** Prioritise both the build and its result, even if a worker has already finished it. */
    void makeUrgent(MeshJob job) {
        synchronized (lock) {
            finished.promote(job);
            if (!waiting.remove(job)) return;
            urgent.add(job);
        }
        WorkerPool.wakeForUrgentJob();
    }

    /**
     * Adds sections to a job.
     *
     * @return false if a thread has already taken it
     */
    boolean extend(MeshJob job, int sections) {
        synchronized (lock) {
            if (job.isTaken) return false;
            job.sections |= sections;
            return true;
        }
    }

    void updateDistances(ToDoubleFunction<MeshJob> distance) {
        synchronized (lock) {
            waiting.updateDistances(distance);
        }
    }

    /** Cancels several jobs under one lock acquisition. */
    void cancelAll(List<MeshJob> jobs) {
        if (jobs.isEmpty()) return;
        for (var job : jobs) job.isCancelled = true;
        synchronized (lock) {
            for (var job : jobs) if (!job.isTaken && !waiting.remove(job)) urgent.remove(job);
        }
    }

    /** Drops all jobs. Returns once no thread is working on one. */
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
        for (MeshJob job; (job = takeFinished(false)) != null; ) job.releaseResults();
        if (isInterrupted) Thread.currentThread().interrupt();
    }

    boolean hasFinished() {
        synchronized (lock) {
            return finished.size() != 0;
        }
    }

    /** A job that is done, or null. */
    MeshJob takeFinished(boolean editsOnly) {
        synchronized (lock) {
            return finished.poll(editsOnly);
        }
    }

    /** Returns a partly uploaded column to the front of its queue. An edit can still promote it. */
    void resumeNext(MeshJob job) {
        synchronized (lock) {
            finished.resumeNext(job);
        }
    }

    /** Runs an urgent job, or else waits briefly for another thread to finish one. */
    void helpWithUrgentJobs() {
        var job = take(WorkerPool.URGENT);
        if (job != null) {
            run(MeshScratch.ofGameThread(), job, false);
            return;
        }
        waiter = Thread.currentThread();
        boolean ready;
        synchronized (lock) {
            ready = !finished.edits.isEmpty();
        }
        if (!ready) LockSupport.parkNanos(100_000);
        waiter = null;
    }

    // ---- For the workers.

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
            boolean cancelled = job.isCancelled;
            if (cancelled) job.releaseResults();
            synchronized (lock) {
                if (!cancelled) finished.add(job);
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
            // On a worker, the game may have changed the world in the middle of the build. The game thread has no such
            // excuse.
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
