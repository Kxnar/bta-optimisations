package dev.kxnar.bta.mixin;

import com.mojang.nbt.tags.DoubleArrayTag;
import com.mojang.nbt.tags.ShortArrayTag;
import dev.kxnar.bta.NbtScratch;
import java.io.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(
        value = {ShortArrayTag.class, DoubleArrayTag.class},
        remap = false)
abstract class NbtArrayMixin {
    @Inject(method = "write", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$encode(DataOutput output, CallbackInfo ci) throws IOException {
        if (NbtScratch.encode(this, output)) ci.cancel();
    }

    @Inject(method = "read", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$decode(DataInput input, CallbackInfo ci) throws IOException {
        if (NbtScratch.decode(this, input)) ci.cancel();
    }
}
