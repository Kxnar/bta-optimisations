package btaoptimisations.mixin.save;

import btaoptimisations.save.RegionInput;
import btaoptimisations.save.RegionOutput;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Compresses and decompresses chunks with {@link RegionOutput} and {@link RegionInput}. */
@Mixin(value = RegionFile.class, remap = false)
abstract class RegionStreamsMixin {
    @Redirect(
            method = "getChunkDataOutputStream",
            at = @At(value = "NEW", target = "(Ljava/io/OutputStream;)Ljava/util/zip/DeflaterOutputStream;"),
            allow = 1)
    private DeflaterOutputStream opt$compress(OutputStream output) {
        return new RegionOutput(output);
    }

    @Redirect(
            method = "getChunkDataInputStream",
            at = @At(value = "NEW", target = "(Ljava/io/InputStream;)Ljava/util/zip/InflaterInputStream;"),
            allow = 1)
    private InflaterInputStream opt$inflate(InputStream source) {
        return new RegionInput(source);
    }

    @Redirect(
            method = "getChunkDataInputStream",
            at = @At(value = "NEW", ordinal = 1, target = "(Ljava/io/InputStream;)Ljava/io/DataInputStream;"),
            allow = 1)
    private DataInputStream opt$chunk(InputStream source) {
        return new RegionInput.Source(source);
    }

    /** The compressor is slow if it gets a few bytes at a time. */
    @Redirect(
            method = "getChunkDataOutputStream",
            at = @At(value = "NEW", target = "(Ljava/io/OutputStream;)Ljava/io/DataOutputStream;"),
            allow = 1)
    private DataOutputStream opt$buffer(OutputStream compressor) {
        if (compressor instanceof RegionOutput) return new DataOutputStream(compressor);
        return new DataOutputStream(new BufferedOutputStream(compressor, 8192));
    }
}
