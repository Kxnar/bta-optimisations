package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TrackedSlot;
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

    @Inject(method="cull", at=@At("HEAD"), cancellable=true, allow=1)
    private void opt$cull(CameraFrustum frustum, float partial, CallbackInfo ci) {
        if (opt$tracked != chunkRenderers) {
            opt$tracked = chunkRenderers;
            opt$candidates = null;
            BitSet slots = new BitSet(chunkRenderers.length);
            for (int i = 0; i < chunkRenderers.length; ++i) {
                ChunkRenderer r = chunkRenderers[i];
                if (r.getClass() != ChunkRendererMultiDraw.class || !(r instanceof TrackedSlot slot)) return;
                slot.btaopt$track(slots, i);
            }
            opt$candidates = slots;
        }
        BitSet slots = opt$candidates;
        if (slots == null || slots.cardinality() > chunkRenderers.length / 2) return;
        // Use the original array index, not renderer ID or rank among nonempty sections.
        for (int i = slots.nextSetBit(0); i >= 0; i = slots.nextSetBit(i + 1)) {
            ChunkRenderer r = chunkRenderers[i];
            if (!r.visible || ((i + cullStep) & 15) == 0) r.cull(frustum, partial);
        }
        cullStep++;
        ci.cancel();
    }
}
