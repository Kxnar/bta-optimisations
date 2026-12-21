package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Requests;
import dev.kxnar.bta.StreamProvider;
import net.minecraft.core.world.pos.ChunkPosc;
import dev.kxnar.bta.RegionReadAhead;
import dev.kxnar.bta.NoisePair;
import dev.kxnar.bta.NoiseWindow;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.pos.ChunkPos;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=ChunkProviderThreaded.ChunkGenThread.class, remap=false)
abstract class GeneratorMixin implements NoiseWindow.Demand {
    @Unique private final NoiseWindow opt$window = NoisePair.window();

    @Unique private final RegionReadAhead opt$reads = new RegionReadAhead();

    public RegionReadAhead btaopt$reads() { return opt$reads; }

    public ChunkPos btaopt$next() {
        synchronized (chunkQueueSet) {
            return chunkQueueSet.isEmpty() ? null : new ChunkPos(chunkQueueSet.get(0));
        }
    }

    public NoiseWindow btaopt$window() { return opt$window; }

    public void btaopt$forecast() {
        int x, z;
        synchronized (chunkQueueSet) {
            if (chunkQueueSet.isEmpty()) return;
            var next = chunkQueueSet.get(0);
            x = next.x;
            z = next.z;
        }
        opt$window.prime(x, z);
    }

    @Shadow @Final private ChunkProviderThreaded chunkProvider;
    @Shadow private boolean running;
    @Shadow @Final private AtomicBoolean sleeping;
    @Unique private ChunkPos opt$loading;
    @Unique private long opt$joined;

    @Inject(method="queueChunk",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$enqueue(ChunkPosc pos,CallbackInfo ci) {
        if (!(chunkProvider instanceof StreamProvider provider)) return;
        ci.cancel();
        if (opt$window.closed() || provider.ready(pos)) return;
        synchronized (chunkQueueSet) {
            if (opt$window.closed() || chunkQueueSet.contains(pos)) return;
            // The active request no longer resides in the FIFO but still
            // owns its key through result publication. A mesh probe during
            // that interval must not start a second load of the same column.
            if (opt$loading!=null && opt$loading.equals(pos)) {
                opt$joined++;
                return;
            }
            opt$parked=false;
            provider.offer(pos);
            chunkQueueSet.add(new ChunkPos(pos));
            chunkQueueSet.notifyAll();
        }
    }

    // One FIFO owns request order. Speculative density, base terrain and
    // region lanes may finish out of order, but never publish a live column.
    @Inject(method="run",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$run(CallbackInfo ci) {
        if (!(chunkProvider instanceof StreamProvider provider)) return;
        ci.cancel();
        try {
            while (!opt$window.closed()) {
                boolean idle;
                synchronized (chunkQueueSet) { idle=chunkQueueSet.isEmpty(); }
                if (idle) {
                    provider.idle();
                    if (NoiseWindow.ENABLED) opt$window.idle();
                    if (RegionReadAhead.ENABLED) opt$reads.idle();
                }
                ChunkPos next;
                synchronized (chunkQueueSet) {
                    if (chunkQueueSet.isEmpty() && !opt$window.closed()) {
                        opt$parked=true;
                        sleeping.set(true);
                        try { chunkQueueSet.wait(Integer.MAX_VALUE); }
                        catch (InterruptedException wake) { /* recheck queue and close */ }
                        finally { sleeping.set(false); opt$parked=false; }
                    }
                    if (opt$window.closed()) break;
                    if (chunkQueueSet.isEmpty()) continue;
                    opt$prune(chunkQueueSet,chunkProvider::isChunkLoaded);
                    if (chunkQueueSet.isEmpty()) continue;
                    opt$loading=next=chunkQueueSet.remove(0);
                }
                while (!opt$window.closed() && ((dev.kxnar.bta.FrameStream)(Object)provider).btaopt$full())
                    java.util.concurrent.locks.LockSupport.parkNanos(500_000L);
                if (!opt$window.closed() && !provider.ready(next)) provider.generate(next,opt$window);
                synchronized (chunkQueueSet) { opt$loading=null; }
            }
        } catch (Throwable failure) {
            provider.failed(failure);
            throw failure;
        } finally {
            synchronized (chunkQueueSet) {
                opt$loading=null;
                chunkQueueSet.clear();
                System.out.println("STREAM_WORKER coalesced="+opt$joined);
            }
        }
    }

    @Redirect(method="run",at=@At(value="INVOKE",target=
            "Ljava/util/ArrayList;removeIf(Ljava/util/function/Predicate;)Z"),allow=1)
    private boolean opt$prune(ArrayList<ChunkPos> queue,java.util.function.Predicate<ChunkPos> test) {
        if (queue instanceof Requests pending && chunkProvider instanceof dev.kxnar.bta.Neighbourhood area) {
            Requests.Residents residents=area.btaopt$residents();
            if (residents!=null) return residents.prune(pending);
        }
        return queue.removeIf(test);
    }
    @Unique private volatile boolean opt$parked;

    public boolean btaopt$parked() { return opt$parked; }

    // The original sleeping flag remains true throughout the first load after a wake.
    // Revoke permission to borrow the shared lookup before that load can start.
    @Redirect(method="queueChunk", at=@At(value="INVOKE",
            target="Ljava/util/ArrayList;add(Ljava/lang/Object;)Z"), allow=1)
    private boolean opt$wake(ArrayList<ChunkPos> jobs, Object pos) {
        opt$parked = false;
        return jobs.add((ChunkPos)pos);
    }

    @Redirect(method="run", at=@At(value="INVOKE", target="Ljava/lang/Thread;sleep(J)V"), allow=1)
    private void opt$sleep(long millis) throws InterruptedException {
        try { Thread.sleep(millis); }
        finally { opt$parked = false; }
    }

    // running is a plain field. Closing publishes a volatile stop request even when
    // no density work was requested. A thread woken for shutdown must not start a job.
    @Redirect(method="run", at=@At(value="FIELD", target=
        "Lnet/minecraft/core/world/chunk/provider/ChunkProviderThreaded$ChunkGenThread;running:Z"), allow=1)
    private boolean opt$running(ChunkProviderThreaded.ChunkGenThread self) {
        if (dev.kxnar.bta.FrameStream.INSERT && chunkProvider instanceof dev.kxnar.bta.FrameStream stream) {
            while (!opt$window.closed() && running && stream.btaopt$full())
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
        }
        return !opt$window.closed() && running;
    }

    @Redirect(method="run", at=@At(value="INVOKE", ordinal=1,
            target="Ljava/util/ArrayList;isEmpty()Z"), allow=1)
    private boolean opt$finished(ArrayList<?> jobs) {
        return opt$window.closed() || jobs.isEmpty();
    }

    // Join stale forecasts before Java declares the worker idle. This keeps them
    // inside the existing drain barrier and leaves no deferred CPU work on close.
    @Redirect(method="run", at=@At(value="INVOKE", ordinal=1,
            target="Ljava/util/concurrent/atomic/AtomicBoolean;set(Z)V"), allow=1)
    private void opt$idle(AtomicBoolean sleeping, boolean state) {
        if (NoiseWindow.ENABLED) opt$window.idle();
        if (RegionReadAhead.ENABLED) opt$reads.idle();
        sleeping.set(state);
        // A request queued between the empty check and publication saw sleeping=false.
        // Close that window. Later arrivals see true and use Java's normal interrupt.
        synchronized (chunkQueueSet) {
            if (!chunkQueueSet.isEmpty() || opt$window.closed()) Thread.currentThread().interrupt();
            else opt$parked = true;
        }
    }

    @Inject(method="run", at=@At("RETURN"), allow=1)
    private void opt$discard(CallbackInfo ci) {
        if (opt$window.closed()) synchronized (chunkQueueSet) { chunkQueueSet.clear(); }
    }

    @Inject(method="close", at=@At("HEAD"), allow=1)
    private void opt$close(CallbackInfo ci) {
        opt$window.close();
        if (chunkProvider instanceof StreamProvider) {
            synchronized (chunkQueueSet) { chunkQueueSet.notifyAll(); }
        }
        opt$reads.close();
    }

    @Shadow @Final @Mutable private ArrayList<ChunkPos> chunkQueueSet;

    @Inject(method="<init>", at=@At("RETURN"), allow=1)
    private void opt$index(CallbackInfo ci) {
        if (chunkQueueSet.getClass() == ArrayList.class && chunkQueueSet.isEmpty())
            chunkQueueSet = new Requests();
    }
}
