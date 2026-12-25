package btaoptimisations.mixin.save;

import btaoptimisations.save.FreeSectorIndex;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Reads the two tables at the start of a region file at once, instead of in 2,048 small reads, and does the same
 * for the few numbers that BTA writes byte by byte.
 */
@Mixin(value = RegionFile.class, remap = false)
abstract class RegionHeaderMixin {
    /** Two tables with 1,024 numbers each: where a chunk is, and when it was written. */
    @Unique
    private static final int opt$HEADER_BYTES = 2 * 1024 * 4;

    @Unique
    private static final byte[] opt$blank = new byte[opt$HEADER_BYTES];

    @Unique
    private ByteBuffer opt$header;

    @Unique
    private boolean opt$initialized;

    @Unique
    private boolean opt$shortHeader;

    @Unique
    private final byte[] opt$word = new byte[4];

    @Redirect(method = "<init>", at = @At(value = "NEW", target = "(I)Ljava/util/ArrayList;"), allow = 1)
    private ArrayList<Boolean> opt$sectors(int size) {
        return new FreeSectorIndex(size);
    }

    /** In a new file, BTA fills both tables with zeroes. */
    @Redirect(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;writeInt(I)V"),
            require = 2,
            allow = 2)
    private void opt$initialize(RandomAccessFile file, int zero) throws IOException {
        if (!opt$initialized) {
            file.write(opt$blank);
            opt$initialized = true;
        }
    }

    /** The next number of the tables. If the file is too short, BTA's code has to notice. */
    @Redirect(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;readInt()I"),
            require = 2,
            allow = 2)
    private int opt$next(RandomAccessFile file) throws IOException {
        if (opt$shortHeader) return file.readInt();
        if (opt$header == null) {
            if (file.length() < opt$HEADER_BYTES) {
                opt$shortHeader = true;
                return file.readInt();
            }
            byte[] bytes = new byte[opt$HEADER_BYTES];
            file.readFully(bytes);
            opt$header = ByteBuffer.wrap(bytes);
        }
        return opt$header.getInt();
    }

    @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
    private void opt$done(CallbackInfo ci) {
        opt$header = null;
    }

    @Redirect(
            method = {"write(I[BI)V", "setChunkLocation", "setChunkTimestamp"},
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;writeInt(I)V"),
            require = 3,
            allow = 3)
    private void opt$write(RandomAccessFile file, int value) throws IOException {
        // Four bytes, the highest first. 0x01020304 is written as 1, 2, 3, 4.
        opt$word[0] = (byte) (value >>> 24);
        opt$word[1] = (byte) (value >>> 16);
        opt$word[2] = (byte) (value >>> 8);
        opt$word[3] = (byte) value;
        file.write(opt$word);
    }

    @Redirect(
            method = "getChunkDataInputStream",
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;readInt()I"),
            allow = 1)
    private int opt$length(RandomAccessFile file) throws IOException {
        file.readFully(opt$word);
        // The other way round. A byte from 128 on is negative in Java, and & 255 makes it 128 to 255 again.
        return (opt$word[0] << 24) | ((opt$word[1] & 255) << 16) | ((opt$word[2] & 255) << 8) | (opt$word[3] & 255);
    }
}
