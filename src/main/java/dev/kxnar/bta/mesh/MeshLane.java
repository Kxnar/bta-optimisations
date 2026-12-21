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
    private static final boolean ADAPT=Boolean.getBoolean("btaopt.adaptive");
    private Section.Output lower,upper;
    private Section.Packed first,second;
    private boolean packed;

    boolean whole(Section section) {
        packed=true;
        if (first==null) {
            first=new Section.Packed();
            second=new Section.Packed();
        }
        return local(section,true);
    }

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
        int cut=ADAPT ? section.split() : 8;
        if (cut==16) return local(section,compact);
        section.prepareFilled();
        try {
            job = CompletableFuture.supplyAsync(() -> compact ? section.pack(cut,16,records)
                    : section.mesh(cut,16,destination), WORKER);
        } catch (RejectedExecutionException busy) {
            return ADAPT && local(section,compact);
        }
        boolean local, remote;
        try {
            local = compact ? section.pack(0,cut,first) : section.mesh(0,cut,lower);
        } finally {
            remote = job.join();
        }
        return local && remote;
    }

    private boolean local(Section section,boolean compact) {
        // Reset both outputs, even for fully enclosed sections following a large job.
        return compact ? section.pack(0,16,first) && section.pack(16,16,second)
                       : section.mesh(0,16,lower) && section.mesh(16,16,upper);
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
