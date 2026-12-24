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

/**
 * Writes a chunk into its region file in one piece. BTA writes its length, the kind of compression and the data
 * separately, so the game being killed in between could leave a mix of old and new.
 */
@Mixin(value = RegionFile.class, remap = false)
abstract class RegionWriteMixin {
    @Shadow
    private RandomAccessFile dataFile;

    /** Larger chunks are rare, and written by BTA. */
    @Unique
    private static final int opt$LARGEST = 32768 - 5;

    @Unique
    private static final ThreadLocal<byte[]> opt$region = ThreadLocal.withInitial(() -> new byte[opt$LARGEST + 5]);

    @Unique
    private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    /** After BTA has found a place in the file and moved there. */
    @Inject(
            method = "write(I[BI)V",
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;seek(J)V", shift = At.Shift.AFTER),
            cancellable = true,
            allow = 1)
    private void opt$payload(int sector, byte[] data, int size, CallbackInfo ci) throws IOException {
        if (size < 0 || size > opt$LARGEST || size > data.length || dataFile.getClass() != RandomAccessFile.class)
            return;
        byte[] bytes = opt$region.get();
        int length = size + 1;
        // Four bytes with the length, and one that says it is compressed with zlib.
        bytes[0] = 0;
        bytes[1] = 0;
        bytes[2] = (byte) (length >>> 8);
        bytes[3] = (byte) length;
        bytes[4] = 2;
        System.arraycopy(data, 0, bytes, 5, size);
        dataFile.write(bytes, 0, size + 5);
        if (opt$audit && sector == 2) System.out.println("AUDIT contiguous region payload");
        ci.cancel();
    }
}
