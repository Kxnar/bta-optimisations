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
    private Section.Output lower,upper;
    private Section.Packed first,second;
    private boolean packed;

    public boolean build(Section section) {
        return build(section,false);
    }

    public boolean build(Section section, boolean compact) {
        packed=compact;
        CompletableFuture<Boolean> job;
        if (compact && first==null) {
            first=new Section.Packed();
            second=new Section.Packed();
        } else if (!compact && lower==null) {
            lower=new Section.Output();
            upper=new Section.Output();
        }
        Section.Output destination = upper;
        Section.Packed records = second;
        try {
            job = CompletableFuture.supplyAsync(() -> compact ? section.pack(8,16,records)
                    : section.mesh(8,16,destination), WORKER);
        } catch (RejectedExecutionException busy) {
            return false;
        }
        boolean local, remote;
        try {
            local = compact ? section.pack(0,8,first) : section.mesh(0,8,lower);
        } finally {
            remote = job.join();
        }
        return local && remote;
    }

    public int size() { return packed ? first.size()+second.size() : lower.size()+upper.size(); }

    boolean transfer(java.nio.ByteBuffer packet) {
        return packed && first.transfer(second,packet);
    }

    public int storage() { return packed ? first.storage()+second.storage() : size(); }

    public void write(java.nio.ByteBuffer target) {
        if (packed) {
            first.write(target);
            second.write(target);
        } else target.put(lower.view()).put(upper.view());
    }
}
