package dev.kxnar.bta.mesh;

import java.util.concurrent.*;

/** A bounded fork/join confined to one rebuild. No jobs survive the renderer's call. */
public final class MeshLane {
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS,
            new SynchronousQueue<>(), job -> {
                Thread thread = new Thread(null, job, "BTA section mesh", 0L, false);
                thread.setDaemon(true);
                return thread;
            });
    private final Section.Output lower = new Section.Output(), upper = new Section.Output();

    public boolean build(Section section) {
        CompletableFuture<Boolean> job;
        Section.Output destination = upper;
        try {
            job = CompletableFuture.supplyAsync(() -> section.mesh(8, 16, destination), WORKER);
        } catch (RejectedExecutionException busy) {
            return false;
        }
        boolean local, remote;
        try {
            local = section.mesh(0, 8, lower);
        } finally {
            remote = job.join();
        }
        return local && remote;
    }

    public int size() { return lower.size() + upper.size(); }

    public void write(java.nio.ByteBuffer target) {
        target.put(lower.view()).put(upper.view());
    }
}
