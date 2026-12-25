package btaoptimisations.mesh;

import btaoptimisations.startup.Audit;
import btaoptimisations.threads.Worker;
import btaoptimisations.threads.WorkerPool;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.world.World;

/**
 * The jobs that {@link MeshScheduler} has made and that are not shown yet. Workers take the nearest one. The game thread
 * helps with urgent ones.
 */
final class MeshJobs implements WorkerPool.Source {
    /** Guards the two queues, {@link #running}, and what {@link MeshJob} says. */
    private final Object lock = new Object();

    private final MeshJobQueue waiting = new MeshJobQueue();
    /** Jobs that the current frame waits for. */
    private final ArrayDeque<MeshJob> urgent = new ArrayDeque<>();
    /** How many jobs are being worked on. */
    private int running;

    private final ConcurrentLinkedQueue<MeshJob> finished = new ConcurrentLinkedQueue<>();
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
            urgent.add(job);
        }
        WorkerPool.wakeForUrgentJob();
    }

    /** Moves a job in front of all others, unless a thread has already taken it. */
    void makeUrgent(MeshJob job) {
        boolean wasWaiting;
        synchronized (lock) {
            wasWaiting = waiting.remove(job);
        }
        if (wasWaiting) addUrgent(job);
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

    void cancel(MeshJob job) {
        job.isCancelled = true;
        synchronized (lock) {
            if (!job.isTaken && !waiting.remove(job)) urgent.remove(job);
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
        for (MeshJob job; (job = finished.poll()) != null; ) job.releaseResults();
        if (isInterrupted) Thread.currentThread().interrupt();
    }

    boolean hasFinished() {
        return !finished.isEmpty();
    }

    /** A job that is done, or null. */
    MeshJob takeFinished() {
        return finished.poll();
    }

    /** Runs an urgent job, or else waits briefly for another thread to finish one. */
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
