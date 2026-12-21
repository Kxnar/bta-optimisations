package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.MeshBatch;
import dev.kxnar.bta.FrameStream;
import java.util.List;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.terrain.ChunkRenderer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value=RenderGlobal.class,remap=false)
abstract class ResidentBatchMixin {
    @Shadow private ChunkRenderer[] chunkRenderers;
    @Shadow @Final private List<ChunkRenderer> dirtyChunks;
    @Shadow @Final private List<ChunkRenderer> nearChunks;
    @Shadow @Final private ChunkRenderer[] toAdd;
    @Unique private int opt$index;
    @Unique private boolean opt$far;
    @Unique private long opt$initialMeshes;
    @Unique private boolean opt$largeBacklog;
    @Unique private int opt$clearCursor;
    @Unique private static final boolean opt$clear=FrameStream.BURST && dev.kxnar.bta.mesh.Backend.DIRECT
            && !Boolean.getBoolean("btaopt.disable.clearMeshes");

    // Once near work is done, borrow a bounded slice for uncompiled air.
    // No extra priority selection or speculative requests. The real rebuild
    // updates visibility, region membership and the empty pass as usual.
    @Unique private void opt$clearWave() {
        if (!opt$clear || chunkRenderers==null || chunkRenderers.length==0 || chunkRenderers.length>128*16
                || !nearChunks.isEmpty()
                || dirtyChunks.size()<=128 || !(dirtyChunks instanceof dev.kxnar.bta.DirtyList)) return;
        long start=System.nanoTime();
        for (int i=0,built=0;i<24 && built<6;i++) {
            if (opt$clearCursor>=chunkRenderers.length) opt$clearCursor=0;
            ChunkRenderer r=chunkRenderers[opt$clearCursor++];
            if (r!=null && r.getClass()==net.minecraft.client.render.terrain.ChunkRendererMultiDraw.class
                    && r.isDirty() && r instanceof MeshBatch.Candidate candidate && dirtyChunks.contains(r)
                    && candidate.btaopt$buildClear()) {
                r.setDirty(false);
                dirtyChunks.remove(r);
                built++;
            }
            if (System.nanoTime()-start>=120_000L) break;
        }
    }

    @Inject(method="setWorld",at=@At("HEAD"),allow=1)
    private void opt$beginScene(CallbackInfo ci) {
        MeshBatch.owner().reset();
        opt$initialMeshes=MeshBatch.owner().accepted();
        opt$largeBacklog=false;
    }

    @Unique private boolean opt$canBurst() {
        if (!FrameStream.BURST || dirtyChunks.size()<=128 || !dev.kxnar.bta.mesh.Backend.activeScene()) return false;
        // A short, all-owner queue has no worker latency to overlap. Multiple
        // full selections per frame regressed small-scene FPS. Drain a large
        // wave through its tail once it crosses 512 full column equivalents.
        if (dirtyChunks.size()>512*16) opt$largeBacklog=true;
        // Small grids have little spare work per selection. Repeating the
        // selection there increases p99 while moving between overlapping
        // views. Keep BTA's one selection per call throughout such a view.
        return FrameStream.INSERT || opt$largeBacklog ||
                chunkRenderers.length>128*16 && MeshBatch.owner().accepted()!=opt$initialMeshes;
    }

    @WrapMethod(method="updateDirtyChunks")
    private boolean opt$batch(ICamera camera,Operation<Boolean> original) {
        // Reapply the real selection pass only while the backlog is large.
        // Spare frame time can service many cheap empty or missing sections.
        boolean burst=opt$canBurst();
        long start=burst?System.nanoTime():0;
        // Don't launch another full selection after a costly near pass. During
        // new travel waves favor a single cheap follow-up over a long burst.
        boolean large=opt$largeBacklog || FrameStream.INSERT;
        int limit=large?12:6;
        long budget=large?FrameStream.REBUILD_NS:320_000L;
        long prior=start;
        for (int pass=1;;pass++) {
            opt$index=0;
            opt$far=false;
            boolean done;
            int before=dirtyChunks.size();
            long jobs=burst && !large?MeshBatch.owner().accepted():0;
            try { done=original.call(camera); }
            finally { MeshBatch.owner().finish(); }
            if (!burst && !done) opt$clearWave();
            if (!burst || done || pass>=limit || dirtyChunks.size()>=before || dirtyChunks.size()<=128) return done;
            // Never chain another worker wave onto a completed one in a
            // short queue. Leave that frame's remaining time for submission.
            if (!large && jobs!=MeshBatch.owner().accepted()) return done;
            long now=System.nanoTime();
            if (now-start+(now-prior)>=budget) return done;
            prior=now;
        }
    }

    @Inject(method="updateDirtyChunks",at=@At(value="INVOKE",ordinal=0,target=
            "Lnet/minecraft/client/render/terrain/ChunkRenderer;rebuild(Z)Z"),allow=1)
    private void opt$near(ICamera camera,CallbackInfoReturnable<Boolean> cir) {
        if (dev.kxnar.bta.mesh.Backend.activeScene()) MeshBatch.owner().near(nearChunks,opt$index++);
    }

    @Inject(method="updateDirtyChunks",at=@At(value="INVOKE",ordinal=1,target=
            "Lnet/minecraft/client/render/terrain/ChunkRenderer;rebuild(Z)Z"),allow=1)
    private void opt$far(ICamera camera,CallbackInfoReturnable<Boolean> cir) {
        if (opt$far || !dev.kxnar.bta.mesh.Backend.activeScene()) return;
        opt$far=true;
        MeshBatch.owner().far(toAdd,GameSettings.CHUNK_REBUILDS_PER_FRAME.value);
    }
}
