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
        boolean btaopt$buildClear();
        SectionJob btaopt$snapshot();
        boolean btaopt$forecastNeighbourhood();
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
    // Reserve at most two slots for future-visible neighbours. A result
    // never travels to another world or survives renderer reuse.
    private final IdentityHashMap<Object,SectionJob> staged=new IdentityHashMap<>();
    private boolean ahead;
    private long prebuilt,consumed;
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

    Chunk peek(Residents source,int x,int z) {
        Chunk resident=source.btaopt$peek(cursor.set(x,z));
        if (resident!=null || staged.size()>=2 || !((Object)source instanceof dev.kxnar.bta.StreamProvider provider)) return resident;
        Chunk incoming=provider.visual(cursor);
        if (incoming!=null) ahead=true;
        return incoming;
    }

    FutureTask<Boolean> submit(Section input,MeshLane lane) {
        var task=new FutureTask<Boolean>(() -> lane.whole(input));
        try { POOL.execute(task); }
        catch (RejectedExecutionException busy) { return null; }
        return task;
    }

    private void offer(ChunkRenderer renderer) {
        if (pending.size()+staged.size()>=WINDOW || renderer==null || renderer.getClass()!=ChunkRendererMultiDraw.class || !renderer.isDirty()
                || pending.containsKey(renderer) || staged.containsKey(renderer) || rejected.contains(renderer)
                || !(renderer instanceof Candidate candidate)) return;
        ahead=false;
        var job=candidate.btaopt$snapshot();
        if (job!=null) {
            if (ahead) {
                job.lease=96;
                staged.put(renderer,job);
                prebuilt++;
            } else pending.put(renderer,job);
            submitted++;
            peak=Math.max(peak,pending.size()+staged.size());
        } else {
            rejected.add(renderer);
        }
    }

    public boolean rejected(Object renderer) { return rejected.contains(renderer); }

    private int predicted;
    public void near(List<ChunkRenderer> list,int current) {
        // Only near rebuilds request loading with priority. Keep both
        // renderer order and the actual ChunkCache constructor untouched.
        if (predicted<current) predicted=current;
        while (predicted<Math.min(current+WINDOW,list.size())) {
            var item=list.get(predicted);
            if (!(item instanceof Candidate c) || !c.btaopt$forecastNeighbourhood()) break;
            predicted++;
        }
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
        if (job==null && !staged.isEmpty()) job=staged.remove(renderer);
        if (job!=null) { job.discard(); cancelled++; }
    }

    public SectionJob take(Object renderer,net.minecraft.core.world.chunk.ChunkCache actual,int capacity) {
        SectionJob job=pending.remove(renderer);
        if (job==null && !staged.isEmpty()) job=staged.remove(renderer);
        if (job==null) return null;
        if (job.resolve(actual,capacity)) {
            if (job.lease>0) consumed++;
            used++;
            return job;
        }
        cancelled++;
        return null;
    }

    public void reset() {
        for (SectionJob job:staged.values()) job.discard();
        cancelled+=staged.size();
        staged.clear();
        finish();
    }

    public void finish() {
        if (!staged.isEmpty()) {
            var it=staged.values().iterator();
            while (it.hasNext()) {
                SectionJob job=it.next();
                if (--job.lease==0) {
                    it.remove();
                    job.discard();
                    cancelled++;
                }
            }
        }
        next=predicted=0;
        rejected.clear();
        if (pending.isEmpty()) return;
        for (SectionJob job:pending.values()) job.discard();
        cancelled+=pending.size();
        pending.clear();
    }

    public String stats() {
        return " jobs="+submitted+" used="+used+" cancelled="+cancelled+" peak="+peak+" pending="+(pending.size()+staged.size())
                +" prebuilt="+prebuilt+" consumed="+consumed;
    }
}
