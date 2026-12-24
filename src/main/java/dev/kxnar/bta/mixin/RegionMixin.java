package dev.kxnar.bta.mixin;

import dev.kxnar.bta.RegionInput;
import dev.kxnar.bta.RegionOutput;
import java.io.*;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = RegionFile.class, remap = false)
abstract class RegionMixin {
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

    // Batch the many tiny NBT primitive writes before entering native zlib.
    // Java still owns framing, compression level, close and publication.
    @Redirect(
            method = "getChunkDataOutputStream",
            at = @At(value = "NEW", target = "(Ljava/io/OutputStream;)Ljava/io/DataOutputStream;"),
            allow = 1)
    private DataOutputStream opt$buffer(OutputStream compressor) {
        if (compressor instanceof RegionOutput output) {
            var page = dev.kxnar.bta.SaveBatch.stream(output);
            if (page != null) return page;
            return new DataOutputStream(output);
        }
        return new DataOutputStream(new BufferedOutputStream(compressor, 8192));
    }
}
