package dev.kxnar.bta.mesh;

import java.util.*;
import java.util.concurrent.*;
import net.minecraft.client.render.terrain.*;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkPos;

/** Owner-side lookahead. No worker ever sees the provider, a live chunk or a renderer. */
public final class MeshBatch {
    public interface Residents { Chunk btaopt$peek(ChunkPos key); }
    public interface Candidate {
        SectionJob btaopt$snapshot();
        int btaopt$visibility(dev.kxnar.bta.ViewState view);
    }

    private static final int WINDOW=6;
    private static final ThreadPoolExecutor POOL=new ThreadPoolExecutor(2,2,5,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(WINDOW),r -> {
                Thread thread=new Thread(null,r,"BTA immutable mesh",0,false);
                thread.setDaemon(true);
                return thread;
            });
    static { POOL.allowCoreThreadTimeOut(true); }

    private static final ThreadLocal<MeshBatch> LOCAL=ThreadLocal.withInitial(MeshBatch::new);
    private final IdentityHashMap<Object,SectionJob> pending=new IdentityHashMap<>();
    private final Set<Object> rejected=Collections.newSetFromMap(new IdentityHashMap<>());
    private final ArrayDeque<SectionJob.Scratch> available=new ArrayDeque<>();
    private final ChunkPos cursor=new ChunkPos();
    private int next;
    long submitted,used,cancelled,peak,waitNs;
    static final boolean TIMED=Boolean.getBoolean("btaopt.vkProfile");
    public long waitTime() { return waitNs; }

    public static MeshBatch owner() { return LOCAL.get(); }
    public long accepted() { return used; }

    SectionJob.Scratch borrow() {
        var scratch=available.poll();
        return scratch!=null ? scratch : new SectionJob.Scratch();
    }

    void release(SectionJob.Scratch scratch) {
        if (available.size()<WINDOW) available.push(scratch);
    }

    Chunk peek(Residents source,int x,int z) { return source.btaopt$peek(cursor.set(x,z)); }

    FutureTask<Boolean> submit(Section input,MeshLane lane) {
        var task=new FutureTask<Boolean>(() -> lane.whole(input));
        try { POOL.execute(task); }
        catch (RejectedExecutionException busy) { return null; }
        return task;
    }

    private void offer(ChunkRenderer renderer) {
        if (pending.size()>=WINDOW || renderer==null || renderer.getClass()!=ChunkRendererMultiDraw.class || !renderer.isDirty()
                || pending.containsKey(renderer) || rejected.contains(renderer)
                || !(renderer instanceof Candidate candidate)) return;
        var job=candidate.btaopt$snapshot();
        if (job!=null) {
            pending.put(renderer,job);
            submitted++;
            peak=Math.max(peak,pending.size());
        } else {
            rejected.add(renderer);
        }
    }

    public boolean rejected(Object renderer) { return rejected.contains(renderer); }

    public void near(List<ChunkRenderer> list,int current) {
        for (; next<Math.min(list.size(),current+WINDOW); next++) offer(list.get(next));
    }

    public void far(ChunkRenderer[] list,int limit) {
        for (int i=limit-1;i>=0 && pending.size()<WINDOW;i--) {
            if (list[i]!=null && !list[i].visible && i!=limit-1) break;
            offer(list[i]);
        }
    }

    public void cancel(Object renderer) {
        SectionJob job=pending.remove(renderer);
        if (job!=null) { job.discard(); cancelled++; }
    }

    public SectionJob take(Object renderer,net.minecraft.core.world.chunk.ChunkCache actual,int capacity) {
        SectionJob job=pending.remove(renderer);
        if (job==null) return null;
        if (job.resolve(actual,capacity)) { used++; return job; }
        cancelled++;
        return null;
    }

    public void finish() {
        next=0;
        rejected.clear();
        if (pending.isEmpty()) return;
        for (SectionJob job:pending.values()) job.discard();
        cancelled+=pending.size();
        pending.clear();
    }

    public String stats() {
        return " jobs="+submitted+" used="+used+" cancelled="+cancelled+" peak="+peak+" pending="+pending.size();
    }
}
