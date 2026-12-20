package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TrackedSlot;
import dev.kxnar.bta.DirtyList;
import java.util.BitSet;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=ChunkRendererMultiDraw.class, remap=false)
abstract class SlotMixin implements TrackedSlot {
    @Unique private BitSet opt$slots, opt$pending;
    @Unique private int opt$slot;

    @Unique private DirtyList opt$owner;
    @Unique private boolean opt$visible;

    public void btaopt$owner(DirtyList owner) {
        opt$owner = owner;
        opt$visible = ((ChunkRendererMultiDraw)(Object)this).visible;
    }

    @Inject(method="cull", at=@At("RETURN"), allow=1)
    private void opt$visibility(CallbackInfo ci) {
        if (opt$owner == null) return;
        ChunkRendererMultiDraw renderer = (ChunkRendererMultiDraw)(Object)this;
        if (opt$visible != renderer.visible) {
            opt$visible = renderer.visible;
            opt$owner.invalidate(renderer);
        }
    }

    public void btaopt$track(BitSet slots, BitSet pending, int index) {
        opt$slots = slots;
        opt$pending = pending;
        opt$slot = index;
        opt$refresh();
    }

    @Unique private void opt$refresh() {
        if (opt$slots == null) return;
        boolean active = !((ChunkRendererMultiDraw)(Object)this).isEmpty();
        opt$slots.set(opt$slot, active);
        opt$pending.set(opt$slot, active);
    }

    @Inject(method="reset", at=@At("RETURN"), allow=1)
    private void opt$reset(CallbackInfo ci) {
        if (opt$owner != null) {
            opt$visible = false;
            opt$owner.invalidate((ChunkRendererMultiDraw)(Object)this);
        }
        // Uncompiled counts as nonempty even with both empty bits set.
        opt$refresh();
    }

    @Inject(method="rebuild", at=@At("RETURN"), require=3, allow=3)
    private void opt$rebuilt(boolean priority, CallbackInfoReturnable<Boolean> cir) {
        opt$refresh();
    }
}
