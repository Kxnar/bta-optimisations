package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Requests;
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

    // Join stale forecasts before Java declares the worker idle. This keeps them
    // inside the existing drain barrier and leaves no deferred CPU work on close.
    @Redirect(method="run", at=@At(value="INVOKE", ordinal=1,
            target="Ljava/util/concurrent/atomic/AtomicBoolean;set(Z)V"), allow=1)
    private void opt$idle(AtomicBoolean sleeping, boolean state) {
        if (!NoiseWindow.ENABLED) {
            sleeping.set(state);
            return;
        }
        opt$window.idle();
        sleeping.set(state);
        // A request queued between the empty check and publication saw sleeping=false.
        // Close that window. Later arrivals see true and use Java's normal interrupt.
        synchronized (chunkQueueSet) {
            if (!chunkQueueSet.isEmpty() || opt$window.closed()) Thread.currentThread().interrupt();
        }
    }

    @Inject(method="close", at=@At("HEAD"), allow=1)
    private void opt$close(CallbackInfo ci) { opt$window.close(); }

    @Shadow @Final @Mutable private ArrayList<ChunkPos> chunkQueueSet;

    @Inject(method="<init>", at=@At("RETURN"), allow=1)
    private void opt$index(CallbackInfo ci) {
        if (chunkQueueSet.getClass() == ArrayList.class && chunkQueueSet.isEmpty())
            chunkQueueSet = new Requests();
    }
}
