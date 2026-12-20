package dev.kxnar.bta.mixin;

import dev.kxnar.bta.TrackedSlot;
import java.util.BitSet;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=ChunkRendererMultiDraw.class, remap=false)
abstract class SlotMixin implements TrackedSlot {
    @Unique private BitSet opt$slots;
    @Unique private int opt$slot;

    public void btaopt$track(BitSet slots, int index) {
        opt$slots = slots;
        opt$slot = index;
        opt$refresh();
    }

    @Unique private void opt$refresh() {
        if (opt$slots != null) opt$slots.set(opt$slot, !((ChunkRendererMultiDraw)(Object)this).isEmpty());
    }

    @Inject(method="reset", at=@At("RETURN"), allow=1)
    private void opt$reset(CallbackInfo ci) {
        // Uncompiled counts as nonempty even with both empty bits set.
        opt$refresh();
    }

    @Inject(method="rebuild", at=@At("RETURN"), require=3, allow=3)
    private void opt$rebuilt(boolean priority, CallbackInfoReturnable<Boolean> cir) {
        opt$refresh();
    }
}
