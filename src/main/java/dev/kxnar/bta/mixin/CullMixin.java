package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TrackedSlot;
import dev.kxnar.bta.ViewState;
import java.util.BitSet;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.culling.CameraFrustum;
import net.minecraft.client.render.terrain.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=RenderGlobal.class, remap=false)
abstract class CullMixin {
    @Shadow private ChunkRenderer[] chunkRenderers;
    @Shadow int cullStep;
    @Unique private ChunkRenderer[] opt$tracked;
    @Unique private BitSet opt$candidates;
    @Unique private dev.kxnar.bta.VisibilityRows opt$rows;

    @Unique private BitSet opt$pending;
    @Unique private final ViewState opt$view = new ViewState();
    @Unique private static final boolean opt$auditFrustum = Boolean.getBoolean("btaopt.audit");
    @Unique private int opt$skipped;
    @Unique private static final boolean opt$fast=dev.kxnar.bta.mesh.Backend.FAST_SCENE;

    @Unique private void opt$init() {
        opt$tracked = chunkRenderers;
        opt$candidates = null;
        opt$view.invalidate();
        opt$pending = new BitSet(chunkRenderers.length);
        BitSet slots = new BitSet(chunkRenderers.length);
        boolean grouped=opt$fast && !Boolean.getBoolean("btaopt.disable.visibilityRows");
        for (int i = 0; i < chunkRenderers.length; ++i) {
            ChunkRenderer r = chunkRenderers[i];
            if (r.getClass() != ChunkRendererMultiDraw.class || !(r instanceof TrackedSlot slot)
                    || (opt$fast && !(r instanceof dev.kxnar.bta.mesh.MeshBatch.Candidate))) return;
            if (grouped && slot.btaopt$position()==null) grouped=false;
        }
        opt$rows=grouped?new dev.kxnar.bta.VisibilityRows(chunkRenderers.length):null;
        for (int i=0;i<chunkRenderers.length;i++) {
            ((TrackedSlot)chunkRenderers[i]).btaopt$track(slots, opt$pending, i,opt$rows);
        }
        opt$candidates = slots;
    }

    @Unique private void opt$auditStable(BitSet slots, CameraFrustum frustum, float partial) {
        for (int i = slots.nextSetBit(0); i >= 0; i = slots.nextSetBit(i + 1)) {
            ChunkRenderer r = chunkRenderers[i];
            if (opt$pending.get(i) || (r.visible && ((i + cullStep) & 15) != 0)) continue;
            boolean previous = r.visible;
            r.cull(frustum, partial);
            if (r.visible != previous) throw new AssertionError("stale frustum result " + i);
            if (++opt$skipped == 10000) System.out.println("AUDIT exact frustum reuses=10000");
        }
    }

    @Inject(method="cull", at=@At("HEAD"), cancellable=true, allow=1)
    private void opt$cull(CameraFrustum frustum, float partial, CallbackInfo ci) {
        if (opt$tracked != chunkRenderers) opt$init();
        BitSet slots = opt$candidates;
        if (slots == null || (!opt$fast && slots.cardinality() > chunkRenderers.length / 2)) {
            opt$view.invalidate();
            return;
        }
        boolean stable = (Object)frustum instanceof ViewState.Source source && source.btaopt$match(opt$view, partial);
        if (!stable) opt$pending.clear();
        else if (opt$auditFrustum) opt$auditStable(slots, frustum, partial);
        BitSet active = stable ? opt$pending : slots;
        int step = cullStep;
        ChunkRenderer[] list = chunkRenderers;
        if (!stable && opt$rows!=null && opt$view.bound()) {
            opt$rows.cull(list,opt$pending,step,frustum,partial,opt$view);
            cullStep=step+1;
            ci.cancel();
            return;
        }
        for (int i = active.nextSetBit(0); i >= 0; i = active.nextSetBit(i + 1)) {
            ChunkRenderer r = list[i];
            if (!r.visible || ((i + step) & 15) == 0) {
                if (opt$fast && opt$view.bound()) {
                    int expected=((dev.kxnar.bta.mesh.MeshBatch.Candidate)r).btaopt$visibility(opt$view);
                    if (opt$auditFrustum || expected<0 || (expected!=0)!=r.visible) r.cull(frustum,partial);
                    if (opt$auditFrustum && expected>=0 && (expected!=0)!=r.visible) throw new AssertionError("changed visible slot "+i);
                } else r.cull(frustum, partial);
                if (stable) active.clear(i);
            } else if (!stable) {
                opt$pending.set(i);
            }
        }
        cullStep = step + 1;
        ci.cancel();
    }
}
