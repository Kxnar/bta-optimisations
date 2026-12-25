package btaoptimisations.mixin.save;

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

    /** Four bytes with the length, and one with the kind of compression. */
    @Unique
    private static final int opt$PREFIX_BYTES = 5;

    @Unique
    private static final int opt$ZLIB = 2;

    /** Larger chunks are rare, and written by BTA. */
    @Unique
    private static final int opt$MAX_SIZE = 32768 - opt$PREFIX_BYTES;

    @Unique
    private static final ThreadLocal<byte[]> opt$buffer =
            ThreadLocal.withInitial(() -> new byte[opt$PREFIX_BYTES + opt$MAX_SIZE]);

    /** After BTA has found a place in the file and moved there. */
    @Inject(
            method = "write(I[BI)V",
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;seek(J)V", shift = At.Shift.AFTER),
            cancellable = true,
            allow = 1)
    private void opt$payload(int sector, byte[] data, int size, CallbackInfo ci) throws IOException {
        if (size < 0 || size > opt$MAX_SIZE || size > data.length || dataFile.getClass() != RandomAccessFile.class)
            return;
        byte[] bytes = opt$buffer.get();
        // The length counts the byte after it as well. It fits into two bytes, so the higher two are 0.
        int length = size + 1;
        bytes[0] = 0;
        bytes[1] = 0;
        bytes[2] = (byte) (length >>> 8);
        bytes[3] = (byte) length;
        bytes[4] = opt$ZLIB;
        System.arraycopy(data, 0, bytes, opt$PREFIX_BYTES, size);
        dataFile.write(bytes, 0, opt$PREFIX_BYTES + size);
        ci.cancel();
    }
}
