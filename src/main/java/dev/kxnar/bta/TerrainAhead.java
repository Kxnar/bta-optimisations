package dev.kxnar.bta;

import java.util.*;
import java.util.concurrent.*;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.provider.BiomeProviderOverworld;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.perlin.overworld.*;
import net.minecraft.core.world.pos.ChunkPos;

/** Private, cancellable preparation of several columns before the synchronous
 * loader reaches them. A disk hit always wins. Workers have no provider access
 * and cannot publish chunks, mutate the world's climate banks or run features.
 */
final class TerrainAhead {
    private static final int LIMIT=6;
    private final World world;
    private final ArrayDeque<Lane> available=new ArrayDeque<>(2);
    private final ThreadPoolExecutor pool=new ThreadPoolExecutor(2,2,3,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(LIMIT),task->{
                var t=new Thread(null,task,"BTA column preparation",0,false);
                t.setDaemon(true);
                return t;
            });
    private final ArrayList<Request> pending=new ArrayList<>(LIMIT);
    private volatile boolean closed;
    private int offered,used,discarded;
    private static final class Lane {
        final BiomeProviderOverworld climate;
        final DensityGeneratorOverworld density;
        final Chunk input;
        Lane(World w) {
            climate=new BiomeProviderOverworld(w);
            density=new DensityGeneratorOverworld(w);
            input=new Chunk(w,new ChunkPos());
        }
    }

    TerrainAhead(World world) {
        this.world=world;
        available.add(new Lane(world));
        available.add(new Lane(world));
        pool.allowCoreThreadTimeOut(true);
    }

    private final class Request extends CompletableFuture<BaseTerrain.Layers> implements Runnable {
        final BaseTerrain.Layout key;
        final double[] heat=new double[256],humidity=new double[256];
        Request(BaseTerrain.Layout key) { this.key=key; }
        @Override public void run() {
            if (closed) { complete(null); return; }
            Lane lane;
            synchronized (available) { lane=available.remove(); }
            try {
                int x=key.x(),z=key.z();
                lane.input.pos.set(x,z);
                lane.input.temperature=lane.climate.getTemperatures(heat,x*16,z*16,16,16);
                lane.input.humidity=lane.climate.getHumidities(humidity,x*16,z*16,16,16);
                var result=closed?null:BaseTerrain.compute(key,lane.density,lane.input);
                complete(result);
            } catch (Throwable error) { completeExceptionally(error); }
            finally {
                lane.input.temperature=lane.input.humidity=null;
                synchronized (available) { available.add(lane); }
            }
        }
    }

    synchronized boolean offer(int x,int z) {
        if (closed || pending.size()==LIMIT) return false;
        for (Request r:pending) if (r.key.x()==x && r.key.z()==z) return true;
        var key=BaseTerrain.Layout.read(world,x,z);
        if (key==null) return false;
        Request request=new Request(key);
        try { pool.execute(request); }
        catch (RejectedExecutionException full) { return false; }
        pending.add(request);
        offered++;
        return true;
    }

    private synchronized Request remove(int x,int z) {
        for (int i=0;i<pending.size();i++) {
            Request r=pending.get(i);
            if (r.key.x()==x && r.key.z()==z) return pending.remove(i);
        }
        return null;
    }

    void discard(int x,int z) {
        Request r=remove(x,z);
        if (r==null) return;
        if (pool.remove(r)) r.complete(null);
        else resolve(r);
        discarded++;
    }

    private static BaseTerrain.Layers resolve(Request r) {
        try { return r.join(); }
        catch (CompletionException failure) {
            if (failure.getCause() instanceof Error fatal) throw fatal;
            if (Boolean.getBoolean("btaopt.audit")) throw failure;
            return null;
        }
    }

    BaseTerrain.Layers take(BaseTerrain.Layout layout,Chunk chunk) {
        Request r=remove(layout.x(),layout.z());
        if (r==null) return null;
        BaseTerrain.Layers result=resolve(r);
        if (result!=null && r.key.equals(layout) && Arrays.equals(r.heat,chunk.temperature)
                && Arrays.equals(r.humidity,chunk.humidity)) {
            used++;
            return result;
        }
        discarded++;
        return null;
    }

    synchronized void drain() {
        for (Request r:pending) {
            if (pool.remove(r)) r.complete(null);
            else resolve(r);
            discarded++;
        }
        pending.clear();
    }

    void close() {
        closed=true;
        drain();
        pool.shutdown();
        boolean interrupted=false;
        while (!pool.isTerminated()) try { pool.awaitTermination(1,TimeUnit.SECONDS); }
        catch (InterruptedException e) { interrupted=true; }
        if (interrupted) Thread.currentThread().interrupt();
        System.out.println("TERRAIN_AHEAD offered="+offered+" used="+used+" discarded="+discarded);
    }
}
