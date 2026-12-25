package btaoptimisations.mixin.save;

import btaoptimisations.save.NbtArrayCodec;
import com.mojang.nbt.tags.DoubleArrayTag;
import com.mojang.nbt.tags.ShortArrayTag;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reads and writes arrays of numbers as a whole ({@link NbtArrayCodec}), not number by number. */
@Mixin(
        value = {ShortArrayTag.class, DoubleArrayTag.class},
        remap = false)
abstract class NbtArrayMixin {
    @Inject(method = "write", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$encode(DataOutput output, CallbackInfo ci) throws IOException {
        if (NbtArrayCodec.encode(this, output)) ci.cancel();
    }

    @Inject(method = "read", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$decode(DataInput input, CallbackInfo ci) throws IOException {
        if (NbtArrayCodec.decode(this, input)) ci.cancel();
    }
}
