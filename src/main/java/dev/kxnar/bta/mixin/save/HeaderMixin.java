package dev.kxnar.bta.mixin.save;

import dev.kxnar.bta.save.FreeSectorIndex;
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

@Mixin(value = RegionFile.class, remap = false)
abstract class HeaderMixin {
    @Unique
    private static final byte[] opt$blank = new byte[8192];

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

    // Both constructor loops write exactly 1024 zeroes, from offset zero.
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

    // Read both tables together. A pre-existing truncated header must still visit every
    // complete entry and encounter EOF in Java's original loop.
    @Redirect(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;readInt()I"),
            require = 2,
            allow = 2)
    private int opt$next(RandomAccessFile file) throws IOException {
        if (opt$shortHeader) return file.readInt();
        if (opt$header == null) {
            if (file.length() < 8192) {
                opt$shortHeader = true;
                return file.readInt();
            }
            byte[] bytes = new byte[8192];
            file.readFully(bytes);
            opt$header = ByteBuffer.wrap(bytes);
        }
        return opt$header.getInt();
    }

    @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
    private void opt$done(CallbackInfo ci) {
        opt$header = null;
    }

    // All these calls run under this RegionFile's monitor. Leave payload, location and
    // timestamp operations in the same order, with the same seeks and failure boundaries.
    @Redirect(
            method = {"write(I[BI)V", "setChunkLocation", "setChunkTimestamp"},
            at = @At(value = "INVOKE", target = "Ljava/io/RandomAccessFile;writeInt(I)V"),
            require = 3,
            allow = 3)
    private void opt$write(RandomAccessFile file, int value) throws IOException {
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
        return (opt$word[0] << 24) | ((opt$word[1] & 255) << 16) | ((opt$word[2] & 255) << 8) | (opt$word[3] & 255);
    }
}
