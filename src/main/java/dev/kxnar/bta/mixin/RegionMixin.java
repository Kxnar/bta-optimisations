package dev.kxnar.bta.mixin;

import java.io.*;
import java.util.zip.DeflaterOutputStream;
import dev.kxnar.bta.RegionOutput;
import dev.kxnar.bta.RegionPipeline;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=RegionFile.class, remap=false)
abstract class RegionMixin {
    @Unique private static final boolean opt$pipeline = Boolean.getBoolean("btaopt.pipeline")
            || Boolean.getBoolean("btaopt.audit");
    @Redirect(method="getChunkDataOutputStream", at=@At(value="NEW",
            target="(Ljava/io/OutputStream;)Ljava/util/zip/DeflaterOutputStream;"), allow=1)
    private DeflaterOutputStream opt$compress(OutputStream output) {
        return new RegionOutput(output);
    }

    // Batch the many tiny NBT primitive writes before entering native zlib.
    // Java still owns framing, compression level, close and publication.
    @Redirect(method="getChunkDataOutputStream", at=@At(value="NEW",
            target="(Ljava/io/OutputStream;)Ljava/io/DataOutputStream;"), allow=1)
    private DataOutputStream opt$buffer(OutputStream compressor) {
        if (opt$pipeline && compressor instanceof RegionOutput region)
            return new DataOutputStream(new RegionPipeline(region));
        return new DataOutputStream(new BufferedOutputStream(compressor, 8192));
    }
}
