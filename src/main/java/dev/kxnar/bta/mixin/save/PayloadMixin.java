package dev.kxnar.bta.mixin.save;

import java.io.IOException;
import java.io.RandomAccessFile;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = RegionFile.class, remap = false)
abstract class PayloadMixin {
    @Shadow
    private RandomAccessFile dataFile;

    @Unique
    private static final ThreadLocal<byte[]> opt$region = ThreadLocal.withInitial(() -> new byte[32768]);

    @Unique
    private static final boolean opt$auditPayload = Boolean.getBoolean("btaopt.audit");

    // Under the file monitor, after Java selected a sector and sought to it.
    // Leave allocation, location and timestamp writes and IOException handling in Java.
    @Inject(
            method = "write(I[BI)V",
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;seek(J)V", shift = At.Shift.AFTER),
            cancellable = true,
            allow = 1)
    private void opt$payload(int sector, byte[] data, int size, CallbackInfo ci) throws IOException {
        if (size < 0 || size > 32763 || size > data.length || dataFile.getClass() != RandomAccessFile.class) return;
        byte[] bytes = opt$region.get();
        int length = size + 1;
        bytes[0] = 0;
        bytes[1] = 0;
        bytes[2] = (byte) (length >>> 8);
        bytes[3] = (byte) length;
        bytes[4] = 2;
        System.arraycopy(data, 0, bytes, 5, size);
        dataFile.write(bytes, 0, size + 5);
        if (opt$auditPayload && sector == 2) System.out.println("AUDIT contiguous region payload");
        ci.cancel();
    }
}
